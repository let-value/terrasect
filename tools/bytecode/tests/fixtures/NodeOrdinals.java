import java.nio.file.Files;
import java.nio.file.Path;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.tree.ClassNode;

public class NodeOrdinals {
  public static void main(String[] args) throws Exception {
    ClassNode node = new ClassNode();
    new ClassReader(Files.readAllBytes(Path.of(args[0]))).accept(node, 0);
    var method = node.methods.stream().filter(m -> m.name.equals(args[1]) && m.desc.equals(args[2])).findFirst().orElseThrow();
    for (int i = 0; i < method.instructions.size(); i++)
      System.out.println(i + " " + method.instructions.get(i).getOpcode());
  }
}
