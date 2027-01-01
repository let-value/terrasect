import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.TreeSet;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.Handle;
import org.objectweb.asm.Label;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;

public final class CallSites {
  private record Site(String entry, String sourceFile, String caller, String targetDescriptor,
      String kind, int line, int ordinal, int bci, boolean handle) {}

  private static final class Scan {
    final String owner;
    final String name;
    final String descriptor;
    final List<Site> sites = new ArrayList<>();
    final TreeSet<String> declared = new TreeSet<>();
    boolean ownerSeen;
    int classes;
    int failures;

    Scan(String owner, String name, String descriptor) {
      this.owner = owner;
      this.name = name;
      this.descriptor = descriptor;
    }

    void read(byte[] bytes, String entry) {
      classes++;
      List<Site> classSites = new ArrayList<>();
      TreeSet<String> classDeclared = new TreeSet<>();
      boolean[] classOwnerSeen = {false};
      try {
        class OffsetReader extends ClassReader {
          int pending = -1;
          int previous = -1;
          OffsetReader(byte[] data) { super(data); }
          @Override protected void readBytecodeInstructionOffset(int offset) {
            if (pending != -1 || offset <= previous) throw new IllegalArgumentException("invalid bytecode offset sequence");
            pending = offset;
            previous = offset;
          }
          int take() {
            if (pending < 0) throw new IllegalArgumentException("missing bytecode offset");
            int result = pending;
            pending = -1;
            return result;
          }
        }
        OffsetReader reader = new OffsetReader(bytes);
        reader.accept(new ClassVisitor(Opcodes.ASM9) {
          String className;
          String sourceFile;

          @Override
          public void visit(int version, int access, String className, String signature, String superName, String[] interfaces) {
            this.className = className;
            classOwnerSeen[0] |= owner.equals(className);
          }

          @Override
          public void visitSource(String source, String debug) {
            sourceFile = source;
          }

          @Override
          public MethodVisitor visitMethod(int access, String methodName, String methodDesc, String signature, String[] exceptions) {
            if (owner.equals(className) && name.equals(methodName)) classDeclared.add(methodDesc);
            reader.previous = -1;
            if (reader.pending != -1) throw new IllegalArgumentException("unconsumed bytecode offset");
            String caller = className + "." + methodName + methodDesc;
            return new MethodVisitor(Opcodes.ASM9) {
              int line = -1;
              int ordinal;
              int bci;
              void instruction() { ordinal++; bci = reader.take(); }
              @Override public void visitEnd() {
                if (reader.pending != -1) throw new IllegalArgumentException("unconsumed bytecode offset");
              }

              void match(String targetOwner, String targetName, String targetDesc, String kind, boolean handle) {
                if (owner.equals(targetOwner) && name.equals(targetName)
                    && (descriptor == null || descriptor.equals(targetDesc))) {
                  classSites.add(new Site(entry, sourceFile, caller, targetDesc, kind, line, ordinal, bci, handle));
                }
              }

              @Override public void visitLineNumber(int number, Label start) { line = number; }

              @Override
              public void visitInsn(int opcode) {
                instruction();
              }

              @Override
              public void visitIntInsn(int opcode, int operand) { instruction(); }

              @Override
              public void visitVarInsn(int opcode, int var) { instruction(); }

              @Override
              public void visitTypeInsn(int opcode, String type) { instruction(); }

              @Override
              public void visitFieldInsn(int opcode, String owner, String name, String descriptor) { instruction(); }

              @Override
              public void visitMethodInsn(int opcode, String targetOwner, String targetName, String targetDesc, boolean isInterface) {
                instruction();
                String kind = switch (opcode) {
                  case Opcodes.INVOKESTATIC -> "INVOKESTATIC";
                  case Opcodes.INVOKEVIRTUAL -> "INVOKEVIRTUAL";
                  case Opcodes.INVOKESPECIAL -> "INVOKESPECIAL";
                  case Opcodes.INVOKEINTERFACE -> "INVOKEINTERFACE";
                  default -> "OPCODE_" + opcode;
                };
                match(targetOwner, targetName, targetDesc, kind, false);
              }

              @Override public void visitJumpInsn(int opcode, Label label) { instruction(); }
              @Override public void visitLdcInsn(Object value) { instruction(); }
              @Override public void visitIincInsn(int var, int increment) { instruction(); }
              @Override public void visitTableSwitchInsn(int min, int max, Label dflt, Label... labels) { instruction(); }
              @Override public void visitLookupSwitchInsn(Label dflt, int[] keys, Label[] labels) { instruction(); }
              @Override public void visitMultiANewArrayInsn(String desc, int dims) { instruction(); }

              @Override
              public void visitInvokeDynamicInsn(String dynName, String dynDesc, Handle bootstrap, Object... args) {
                instruction();
                handle(bootstrap);
                for (Object arg : args) handle(arg);
              }

              void handle(Object value) {
                if (value instanceof Handle h) {
                  String kind = switch (h.getTag()) {
                    case Opcodes.H_INVOKESTATIC -> "INVOKESTATIC";
                    case Opcodes.H_INVOKEVIRTUAL -> "INVOKEVIRTUAL";
                    case Opcodes.H_INVOKESPECIAL, Opcodes.H_NEWINVOKESPECIAL -> "INVOKESPECIAL";
                    case Opcodes.H_INVOKEINTERFACE -> "INVOKEINTERFACE";
                    default -> "HANDLE_TAG_" + h.getTag();
                  };
                  match(h.getOwner(), h.getName(), h.getDesc(), "potential handle, not direct call / " + kind, true);
                } else if (value instanceof Object[] array) {
                  for (Object nested : array) handle(nested);
                }
              }
            };
          }
        }, 0);
        sites.addAll(classSites);
        declared.addAll(classDeclared);
        ownerSeen |= classOwnerSeen[0];
      } catch (IllegalArgumentException | ArrayIndexOutOfBoundsException malformedClass) {
        failures++;
        System.err.println("PARSE_ERROR entry=" + entry + " error=" + malformedClass.getMessage());
      }
    }
  }

  private static String normalizedOwner(String value) { return value.replace('.', '/'); }

  private static void usage() {
    System.err.println("usage: CallSites <jar|class-dir|class-file> <owner> <method> <descriptor|--all-descriptors> [--handles] [--limit N (default 30, max 200)]");
    System.exit(2);
  }

  public static void main(String[] args) throws Exception {
    if (args.length < 4) usage();
    Path input = Path.of(args[0]);
    String owner = normalizedOwner(args[1]);
    String method = args[2];
    String descriptor = null;
    boolean handles = false;
    int limit = 30;
    boolean allDescriptors = false;
    for (int i = 3; i < args.length; i++) {
      if (args[i].equals("--handles")) handles = true;
      else if (args[i].equals("--all-descriptors")) allDescriptors = true;
      else if (args[i].equals("--limit") && i + 1 < args.length) limit = Integer.parseInt(args[++i]);
      else if (descriptor == null) descriptor = args[i];
      else usage();
    }
    if ((descriptor == null) == !allDescriptors || limit < 1 || limit > 200) usage();
    if (descriptor != null) {
      try {
        Type parsed = Type.getType(descriptor);
        if (parsed.getSort() != Type.METHOD || !parsed.getDescriptor().equals(descriptor)) {
          System.err.println("invalid JVM method descriptor: " + descriptor);
          usage();
        }
      } catch (IllegalArgumentException malformedDescriptor) {
        System.err.println("invalid JVM method descriptor: " + descriptor);
        usage();
      }
    }
    Scan scan = new Scan(owner, method, descriptor);
    String scope;
    if (Files.isDirectory(input)) {
      scope = "directory " + input;
      try (var paths = Files.walk(input)) {
        for (Path path : paths.filter(p -> p.toString().endsWith(".class")).sorted().toList())
          scan.read(Files.readAllBytes(path), input.relativize(path).toString());
      } catch (IOException failure) {
        scan.failures++;
        System.err.println("READ_ERROR partial directory scan=" + input + " error=" + failure.getMessage());
      }
    } else if (input.toString().endsWith(".class")) {
      scope = "single class " + input;
      try {
        scan.read(Files.readAllBytes(input), input.toString());
      } catch (IOException failure) {
        scan.failures++;
        System.err.println("READ_ERROR partial class scan=" + input + " error=" + failure.getMessage());
      }
    } else {
      scope = "jar " + input;
      try (JarFile jar = new JarFile(input.toFile())) {
        List<JarEntry> entries = jar.stream().filter(e -> !e.isDirectory() && e.getName().endsWith(".class"))
            .sorted(Comparator.comparing(JarEntry::getName)).toList();
        for (JarEntry entry : entries) try (var stream = jar.getInputStream(entry)) {
          try {
            scan.read(stream.readAllBytes(), entry.getName());
          } catch (IOException failure) {
            scan.failures++;
            System.err.println("READ_ERROR partial jar scan entry=" + entry.getName() + " error=" + failure.getMessage());
          }
        }
      } catch (IOException failure) {
        scan.failures++;
        System.err.println("READ_ERROR partial jar scan=" + input + " error=" + failure.getMessage());
      }
    }
    final boolean includeHandles = handles;
    List<Site> sites = scan.sites.stream().filter(s -> includeHandles || !s.handle())
        .sorted(Comparator.comparing(Site::caller).thenComparing(Site::entry).thenComparingInt(Site::ordinal)).toList();
    long direct = sites.stream().filter(s -> !s.handle()).count();
    long potential = sites.stream().filter(Site::handle).count();
    System.out.println("target=" + owner + "." + method + (allDescriptors ? " [all descriptors]" : descriptor));
    System.out.println("scope=" + scope + " scannedClasses=" + scan.classes + " failures=" + scan.failures);
    System.out.println("targetOwnerCoverage=" + (scan.ownerSeen ? "owner-in-scan" : "owner-not-in-scan") + " declaredDescriptors=" + scan.declared);
    String declaration = !scan.ownerSeen ? "owner-not-in-scan" : descriptor == null ? "descriptor-set-reported"
        : scan.declared.contains(descriptor) ? "declared" : "descriptor-not-declared-in-scan";
    System.out.println("targetDeclaration=" + declaration + " (call-site count does not establish use or non-use)");
    System.out.println("directCount=" + direct + " potentialHandleCount=" + potential + " skippedHandleCount=" + (handles ? 0 : scan.sites.stream().filter(Site::handle).count()));
    for (int i = 0; i < Math.min(limit, sites.size()); i++) {
      Site site = sites.get(i);
      String sourceName = site.sourceFile() == null ? null
          : site.sourceFile().replace('\\', '/').substring(site.sourceFile().replace('\\', '/').lastIndexOf('/') + 1);
      String source = sourceName == null ? "source=?" : "source=" + sourceName;
      String line = site.line() < 0 ? "line=?" : "line=" + site.line();
      System.out.println(site.kind() + " targetDescriptor=" + site.targetDescriptor() + " entry=" + site.entry()
          + " bci=" + site.bci() + " " + source + " " + line + " insn=" + site.ordinal() + " -> " + site.caller());
    }
    System.out.println("shown=" + Math.min(limit, sites.size()) + " total=" + sites.size() + " truncated=" + (sites.size() > limit));
    if (scan.failures != 0) {
      System.err.println("PARTIAL_SCAN_ERROR: " + scan.failures + " parse/read failure(s); results above are partial.");
      System.exit(1);
    }
  }
}
