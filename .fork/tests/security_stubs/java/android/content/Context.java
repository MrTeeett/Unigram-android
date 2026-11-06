package android.content;
import java.io.File;
public class Context {
 private final File root;
 public Context(File root) { this.root=root; }
 public String getPackageName() { return "org.telegram.messenger.beta"; }
 public File getFilesDir() { return directory("files"); }
 public File getCacheDir() { return directory("cache"); }
 public File getNoBackupFilesDir() { return directory("no-backup"); }
 private File directory(String name) { File file=new File(root,name);file.mkdirs();return file; }
}
