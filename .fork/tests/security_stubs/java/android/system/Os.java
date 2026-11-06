package android.system;
import java.io.FileDescriptor;
public class Os {
 public static void fchmod(FileDescriptor fd,int mode) { }
 public static String readlink(String path) throws ErrnoException {
  java.nio.file.Path file = java.nio.file.Path.of(path);
  try { return java.nio.file.Files.isSymbolicLink(file) ? java.nio.file.Files.readSymbolicLink(file).toString() : null; }
  catch(java.io.IOException e) { throw new RuntimeException(e); }
 }
}
