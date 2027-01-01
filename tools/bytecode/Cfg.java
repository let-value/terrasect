import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.jar.*;
import org.objectweb.asm.*;
import org.objectweb.asm.tree.*;
import org.objectweb.asm.tree.analysis.*;

public class Cfg {
  record Edge(int from, int to, String kind, String label, int source) {}
  static class Block {
    int start, end;
    List<String> events = new ArrayList<>();
    Block(int start, int end) { this.start = start; this.end = end; }
  }
  static String q(String s) {
    StringBuilder out = new StringBuilder("\"");
    for (int i = 0; i < s.length(); i++) {
      char c = s.charAt(i);
      if (c == '\\' || c == '"') out.append('\\').append(c);
      else if (c < 32) out.append(String.format("\\u%04x", (int) c));
      else out.append(c);
    }
    return out.append('"').toString();
  }
  static String opcode(int op) {
    return switch(op) {
      case Opcodes.IRETURN -> "IRETURN"; case Opcodes.LRETURN -> "LRETURN"; case Opcodes.FRETURN -> "FRETURN";
      case Opcodes.DRETURN -> "DRETURN"; case Opcodes.ARETURN -> "ARETURN"; case Opcodes.RETURN -> "RETURN";
      case Opcodes.ATHROW -> "ATHROW"; default -> "opcode " + op;
    };
  }
  static String eventText(AbstractInsnNode n, int i) {
    if (n instanceof MethodInsnNode m) return i + ": call " + m.owner.replace('/', '.') + "." + m.name + m.desc + " (opcode " + m.getOpcode() + ")";
    if (n instanceof InvokeDynamicInsnNode d) return i + ": invokedynamic " + d.name + d.desc;
    if (n instanceof FieldInsnNode f) return i + ": field " + f.owner.replace('/', '.') + "." + f.name + " " + f.desc + " (opcode " + f.getOpcode() + ")";
    int op = n.getOpcode();
    if (op >= Opcodes.IRETURN && op <= Opcodes.RETURN || op == Opcodes.ATHROW) return i + ": " + opcode(op);
    if (mayThrow(n)) return i + ": may throw (opcode " + op + ")";
    return null;
  }
  static String event(AbstractInsnNode n, int i, Integer bci) {
    String text = eventText(n, i);
    if (text != null && bci == null) throw new IllegalArgumentException("event without bytecode offset");
    return text;
  }
  static boolean mayThrow(AbstractInsnNode n) {
    int op = n.getOpcode();
    return n instanceof MethodInsnNode || n instanceof InvokeDynamicInsnNode || n instanceof FieldInsnNode
        || op == Opcodes.NEW || op == Opcodes.NEWARRAY || op == Opcodes.ANEWARRAY || op == Opcodes.MULTIANEWARRAY
        || op >= Opcodes.IALOAD && op <= Opcodes.SALOAD || op >= Opcodes.IASTORE && op <= Opcodes.SASTORE
        || op == Opcodes.ARRAYLENGTH || op == Opcodes.CHECKCAST || op == Opcodes.IDIV || op == Opcodes.IREM
        || op == Opcodes.LDIV || op == Opcodes.LREM || op == Opcodes.ATHROW
        || op == Opcodes.MONITORENTER || op == Opcodes.MONITOREXIT;
  }
  static boolean catchAll(MethodNode m, int i) {
    for (TryCatchBlockNode t : m.tryCatchBlocks)
      if ((t.type == null || t.type.equals("java/lang/Throwable")) && m.instructions.indexOf(t.start) <= i && i < m.instructions.indexOf(t.end)) return true;
    return false;
  }
  static String label(InsnList insns, int from, int to) {
    AbstractInsnNode n = insns.get(from);
    if (n instanceof JumpInsnNode j) return "opcode " + j.getOpcode() + (insns.indexOf(j.label) == to ? " target" : " fallthrough");
    if (n instanceof TableSwitchInsnNode s) {
      List<String> cases = new ArrayList<>(); if (insns.indexOf(s.dflt) == to) cases.add("default");
      for (int k=0;k<s.labels.size();k++) if (insns.indexOf(s.labels.get(k)) == to) cases.add(Integer.toString(s.min+k));
      return String.join(",", cases);
    }
    if (n instanceof LookupSwitchInsnNode s) {
      List<String> cases = new ArrayList<>(); if (insns.indexOf(s.dflt) == to) cases.add("default");
      for (int k=0;k<s.labels.size();k++) if (insns.indexOf(s.labels.get(k)) == to) cases.add(s.keys.get(k).toString());
      return String.join(",", cases);
    }
    return "";
  }
  static List<Set<Integer>> dominators(int n, List<Edge> edges, int entry, boolean reverse, Set<Integer> allowed) {
    List<Set<Integer>> d = new ArrayList<>();
    for (int i=0;i<n;i++) d.add(i == entry ? new TreeSet<>(Set.of(i)) : new TreeSet<>(allowed));
    boolean changed;
    do { changed = false;
      for (int i : allowed) if (i != entry) {
        Set<Integer> intersection = null;
        for (Edge e : edges) {
          int a = reverse ? e.to : e.from, b = reverse ? e.from : e.to;
          if (b == i && allowed.contains(a)) { if (intersection == null) intersection = new TreeSet<>(d.get(a)); else intersection.retainAll(d.get(a)); }
        }
        if (intersection == null) intersection = new TreeSet<>();
        intersection.add(i);
        if (!intersection.equals(d.get(i))) { d.set(i, intersection); changed = true; }
      }
    } while (changed);
    return d;
  }
  static boolean hasNext(List<Edge> edges, int i) {
    for (Edge e : edges) if (e.kind.equals("normal") && e.from == i && e.to == i + 1) return true;
    return false;
  }
  static String bounded(Set<Integer> values) {
    if (values.size() <= 12) return values.toString();
    return values.stream().limit(12).toList() + " ... (" + values.size() + " total)";
  }
  public static void main(String[] args) {
    try { run(args); } catch (Exception e) { System.err.println("cfg: " + e.getMessage()); System.exit(2); }
  }
  static void run(String[] args) throws Exception {
    if (args.length < 4) throw new IllegalArgumentException("usage: Cfg <jar-or-class> <fully.qualified.Class> <method> <JVM-descriptor> [--implicit-exits] [--dot|--json <output-file>]");
    boolean implicit = false; String format = null, output = null;
    for (int i=4;i<args.length;i++) {
      if (args[i].equals("--implicit-exits") && !implicit) implicit = true;
      else if ((args[i].equals("--dot") || args[i].equals("--json")) && format == null && i+1<args.length) { format=args[i]; output=args[++i]; }
      else throw new IllegalArgumentException("invalid option: " + args[i]);
    }
    byte[] bytes;
    if (args[0].endsWith(".jar")) try (JarFile jar = new JarFile(args[0])) {
      var entry = jar.getJarEntry(args[1].replace('.', '/') + ".class");
      if (entry == null) throw new IllegalArgumentException("class not found in jar: " + args[1]);
      try (var in = jar.getInputStream(entry)) { bytes = in.readAllBytes(); }
    } else bytes = Files.readAllBytes(Path.of(args[0]));
    ClassNode c = new ClassNode();
    List<List<Integer>> methodOffsets = new ArrayList<>();
    class OffsetReader extends ClassReader {
      List<Integer> current;
      OffsetReader(byte[] data) { super(data); }
      @Override protected void readBytecodeInstructionOffset(int offset) {
        if (current == null || !current.isEmpty() && offset <= current.get(current.size()-1))
          throw new IllegalArgumentException("invalid bytecode offset sequence");
        current.add(offset);
      }
    }
    OffsetReader reader = new OffsetReader(bytes);
    reader.accept(new ClassVisitor(Opcodes.ASM9, c) {
      @Override public MethodVisitor visitMethod(int access, String name, String desc, String signature, String[] exceptions) {
        reader.current = new ArrayList<>();
        methodOffsets.add(reader.current);
        return super.visitMethod(access, name, desc, signature, exceptions);
      }
    }, 0);
    List<Integer[]> offsets = new ArrayList<>();
    if (c.methods.size() != methodOffsets.size()) throw new IllegalArgumentException("method offset alignment failed");
    for (int k=0;k<c.methods.size();k++) {
      InsnList nodes = c.methods.get(k).instructions;
      List<Integer> captured = methodOffsets.get(k);
      Integer[] mapped = new Integer[nodes.size()]; int next=0;
      for (int i=0;i<nodes.size();i++) if (nodes.get(i).getOpcode() >= 0) {
        if (next >= captured.size()) throw new IllegalArgumentException("missing bytecode offset");
        mapped[i] = captured.get(next++);
      }
      if (next != captured.size()) throw new IllegalArgumentException("extra bytecode offsets");
      offsets.add(mapped);
    }
    if (!c.name.replace('/', '.').equals(args[1])) throw new IllegalArgumentException("class file contains " + c.name.replace('/', '.'));
    MethodNode m = c.methods.stream().filter(x -> x.name.equals(args[2]) && x.desc.equals(args[3])).findFirst().orElseThrow(() -> new IllegalArgumentException("exact method and descriptor not found"));
    if (m.instructions.size() == 0) { System.out.println("No code: " + args[1] + "." + m.name + m.desc); return; }
    InsnList insns = m.instructions; int size = insns.size();
    Integer[] bci = offsets.get(c.methods.indexOf(m));
    List<Edge> raw = new ArrayList<>();
    Analyzer<BasicValue> analyzer = new Analyzer<>(new BasicInterpreter()) {
      protected void newControlFlowEdge(int from, int to) { raw.add(new Edge(from,to,"normal",label(insns,from,to),from)); }
      protected boolean newControlFlowExceptionEdge(int from, TryCatchBlockNode t) {
        raw.add(new Edge(from,insns.indexOf(t.handler),"exception",t.type == null ? "any" : t.type.replace('/', '.'),from)); return true;
      }
    };
    Frame<BasicValue>[] frames = analyzer.analyze(c.name, m);
    boolean[] leader = new boolean[size]; int first = -1;
    for (int i=0;i<size;i++) if (frames[i] != null) { first=i; leader[i]=true; break; }
    if (first < 0) { System.out.println("No reachable code"); return; }
    int[] outgoing = new int[size], incoming = new int[size];
    for (Edge e : raw) if (e.kind.equals("normal")) { outgoing[e.from]++; incoming[e.to]++; }
    for (Edge e : raw) {
      if (e.kind.equals("exception") || e.to != e.from+1 || outgoing[e.from] != 1 || incoming[e.to] != 1) leader[e.to] = true;
      if ((e.kind.equals("exception") || outgoing[e.from] != 1) && e.from+1<size && frames[e.from+1]!=null) leader[e.from+1]=true;
    }
    if (implicit) for (int i=0;i<size;i++) if (frames[i]!=null && mayThrow(insns.get(i))) {
      leader[i]=true;
      if (i+1<size && frames[i+1]!=null) leader[i+1]=true;
    }
    List<Block> blocks = new ArrayList<>(); int[] owner = new int[size]; Arrays.fill(owner,-1);
    for (int i=0;i<size;) {
      if (frames[i] == null) { i++; continue; }
      int start=i, end=i;
      while (end+1<size && frames[end+1]!=null && !leader[end+1] && outgoing[end]==1 && incoming[end+1]==1 && hasNext(raw, end)) { end++; }
      Block b = new Block(start,end); int id=blocks.size(); blocks.add(b);
      for (int j=start;j<=end;j++) { owner[j]=id; String ev=event(insns.get(j),j,bci[j]); if(ev!=null) b.events.add(ev); }
      i=end+1;
    }
    Set<Edge> unique = new LinkedHashSet<>();
    for (Edge e : raw) if (owner[e.from]>=0 && owner[e.to]>=0 && (owner[e.from]!=owner[e.to] || e.to<=e.from || e.kind.equals("exception")))
      unique.add(new Edge(owner[e.from],owner[e.to],e.kind,e.label,e.from));
    List<Edge> edges = new ArrayList<>(unique); int n=blocks.size();
    Set<Integer> all = new TreeSet<>(); for(int i=0;i<n;i++) all.add(i);
    List<Set<Integer>> dom=dominators(n,edges,owner[first],false,all);
    int virtual=n; Set<Integer> exits = new TreeSet<>();
    List<Edge> postEdges=new ArrayList<>(edges);
    for (int i=0;i<size;i++) if (owner[i]>=0) {
      int op=insns.get(i).getOpcode();
      if (op>=Opcodes.IRETURN && op<=Opcodes.RETURN) {
        exits.add(owner[i]); postEdges.add(new Edge(owner[i],virtual,"normal-exit","return",i));
      } else if ((op==Opcodes.ATHROW || implicit && mayThrow(insns.get(i))) && !catchAll(m,i)) {
        exits.add(owner[i]); postEdges.add(new Edge(owner[i],virtual,"exceptional-exit",op==Opcodes.ATHROW ? "athrow" : "may throw",i));
      }
    }
    Set<Integer> canExit=new TreeSet<>(Set.of(virtual)); boolean change;
    do { change=false; for(Edge e:postEdges) if(canExit.contains(e.to) && canExit.add(e.from)) change=true; } while(change);
    List<Set<Integer>> post=dominators(n+1,postEdges,virtual,true,canExit);
    long exceptional=edges.stream().filter(e->e.kind.equals("exception")).count();
    long escaping=postEdges.stream().filter(e->e.kind.equals("exceptional-exit")).count();
    System.out.println(args[1]+"."+m.name+m.desc);
    System.out.println("Reachable blocks="+n+", normal edges="+(edges.size()-exceptional)+", handler edges="+exceptional+", potential exceptional exits="+escaping);
    System.out.println("Entry=B"+owner[first]+"; instruction indices include ASM labels/frames/lines, not byte offsets.");
    System.out.println("Postdominators cover modeled paths to normal or exceptional exit; nontermination excluded. " + (implicit ? "May-throw model is incomplete and overapproximates handlers." : "Implicit exceptional exits are not modeled."));
    int shown=Math.min(n,30);
    for(int i=0;i<shown;i++) { Block b=blocks.get(i); System.out.println("B"+i+" ["+b.start+".."+b.end+"] events="+b.events.size()+" dom="+bounded(dom.get(i))+" postdom="+(canExit.contains(i)?bounded(post.get(i)):"no modeled exit reachable")); }
    if(n>shown) System.out.println("... "+(n-shown)+" more blocks (export for full evidence)");
    if(format!=null) {
      StringBuilder out=new StringBuilder();
      if(format.equals("--json")) {
        out.append("{\n\"method\":").append(q(args[1]+"."+m.name+m.desc)).append(",\n\"entry\":").append(owner[first]).append(",\n\"implicitExceptionalExit\":").append(q(implicit ? "selected may-throw instructions without catch-all or Throwable handler; incomplete and overapproximated" : "not represented")).append(",\n\"postdominatorScope\":\"modeled paths reaching normal or exceptional exit; nontermination excluded; not proof of all runtime exceptions\",\n\"blocks\":[\n");
        for(int i=0;i<n;i++) { if(i>0) out.append(",\n"); Block b=blocks.get(i); out.append("{\"id\":").append(i).append(",\"start\":").append(b.start).append(",\"end\":").append(b.end).append(",\"startBci\":").append(bci[b.start]).append(",\"endBci\":").append(bci[b.end]).append(",\"events\":["); for(int j=0;j<b.events.size();j++){if(j>0)out.append(',');out.append(q(b.events.get(j)));} out.append("],\"dominators\":").append(dom.get(i).toString()).append(",\"postdominators\":").append(canExit.contains(i)?post.get(i).toString():"null").append('}'); }
        out.append("\n],\n\"instructionBci\":").append(Arrays.toString(bci)).append(",\n\"modeledExitBlocks\":").append(exits.toString()).append(",\n\"virtualExit\":").append(virtual).append(",\n\"edges\":[\n");
        for(int i=0;i<postEdges.size();i++){if(i>0)out.append(",\n");Edge e=postEdges.get(i);out.append("{\"from\":").append(e.from).append(",\"to\":").append(e.to).append(",\"kind\":").append(q(e.kind)).append(",\"label\":").append(q(e.label)).append(",\"sourceInstruction\":").append(e.source).append(",\"sourceBci\":").append(bci[e.source]).append('}');} out.append("\n]}\n");
      } else {
        out.append("digraph cfg {\n  node [shape=box];\n");
        for(int i=0;i<n;i++){Block b=blocks.get(i);out.append("  B").append(i).append(" [label=").append(q("B"+i+" ["+b.start+".."+b.end+"]\n"+String.join("\n",b.events))).append("];\n");}
        out.append("  B").append(virtual).append(" [label=\"virtual exit\",shape=oval];\n");
        for(Edge e:postEdges)out.append("  B").append(e.from).append(" -> B").append(e.to).append(" [label=").append(q(e.kind+" @"+e.source+(e.label.isEmpty()?"":" "+e.label))).append(!e.kind.equals("normal")?",style=dashed":"").append("];\n");
        out.append("}\n");
      }
      Files.writeString(Path.of(output),out.toString()); System.out.println("Wrote "+output);
    }
  }
}
