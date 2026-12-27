package io.github.mthli.appine;
public final class Native {
 private static boolean loaded;
 public static synchronized void load(String verifiedLibrary) {
  if (loaded) return;
  if (verifiedLibrary == null) System.loadLibrary("appine");
  else System.load(verifiedLibrary);
  init(false);
  loaded = true;
 }
 private static native void init(boolean verbose);
 public static native void importRootfs(String store,String tarball);
 public static native long start(String store,int tier,boolean gpu);
 public static native int openConsole(long machine,int rows,int columns);
 public static native int spawn(long machine,int console,String program,String[] argv,String[] env);
 public static native void withStore(String store,java.util.function.LongConsumer action) throws java.io.IOException;
 public static native byte[] storeReadFile(long session,String path) throws java.io.IOException;
 public static native void storeWriteFile(long session,String path,byte[] data,int mode,boolean overwrite,int uid,int gid) throws java.io.IOException;
 public static native void writeFile(String store,String path,byte[] data,int mode,boolean overwrite,int uid,int gid) throws java.io.IOException;
 public static native byte[] readFile(String store,String path) throws java.io.IOException;
 public static native int write(long m,int console,byte[] input,int offset,int count);
 public static native void resize(long m,int console,int rows,int cols);
 public static native void closeConsole(long m,int console);
 public static native int read(long machine,int console,byte[] buffer);
 public static native int waitFor(long machine,int pid);
 public static native void stop(long machine);
}
