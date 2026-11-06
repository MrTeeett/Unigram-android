package android.util;
import java.io.*;
import java.nio.file.*;
public final class AtomicFile {
 private final File base;
 public AtomicFile(File file) { base=file; }
 public File getBaseFile() { return base; }
 public void delete() { base.delete(); new File(base.getPath()+".new").delete(); new File(base.getPath()+".bak").delete(); }
 public FileInputStream openRead() throws IOException { return new FileInputStream(base); }
 public FileOutputStream startWrite() throws IOException { base.getParentFile().mkdirs(); return new FileOutputStream(base.getPath()+".new"); }
 public void finishWrite(FileOutputStream output) { try { output.getFD().sync(); output.close(); Files.move(new File(base.getPath()+".new").toPath(),base.toPath(),StandardCopyOption.REPLACE_EXISTING,StandardCopyOption.ATOMIC_MOVE); } catch(IOException e) { throw new RuntimeException(e); } }
 public void failWrite(FileOutputStream output) { try { output.close(); } catch(IOException ignored) { } new File(base.getPath()+".new").delete(); }
}
