import java.io.*; import java.nio.file.*; import java.util.*; import java.util.jar.*;
public class Q {
  static int readInt(Path p,String k,int def)throws Exception{String s=Files.readString(p);int i=s.indexOf("\""+k+"\"");if(i<0)return def;int c=s.indexOf(':',i)+1;int e=c;while(e<s.length() && " -0123456789".indexOf(s.charAt(e))>=0)e++; return Integer.parseInt(s.substring(c,e).replaceAll("[^0-9-]","")); }
  public static void main(String[]a)throws Exception{
    Path jar=Path.of(a[0]);
    try(JarFile jf=new JarFile(jar.toFile())){
      System.out.println("recipes="+Collections.list(jf.entries()).stream().filter(e->e.getName().startsWith("data/powdercraft/recipes/")&&e.getName().endsWith(".json")).count());
      System.out.println("dataMinecraft="+Collections.list(jf.entries()).stream().filter(e->e.getName().startsWith("data/minecraft/")).count());
    }
  }
}
