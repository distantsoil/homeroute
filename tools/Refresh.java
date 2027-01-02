// Copyright 2026 distantsoil
// SPDX-License-Identifier: AGPL-3.0-only
package porter;
import java.io.File;
import java.util.*;
import java.util.regex.Matcher;
import java.nio.file.*;
import java.nio.charset.StandardCharsets;

/** Rebuild only added classes. Cross-check the writer by round-tripping the known installer first. */
public final class Refresh {
    static String render(String prefix, Map<String,String> classes, List<String> desc) throws Exception {
        String raw=Fp.delta(Collections.emptyMap(), Smali.fromTexts(classes));
        int start=raw.indexOf("\nR ")+1;
        if(start==0) throw new IllegalStateException("Missing references");
        TreeSet<String> refs = new TreeSet<>(Arrays.asList(raw.substring(start).split("\n")));
        for(String line:prefix.split("\n")) {
            Matcher m=Names.MREF.matcher(line);
            while(m.find()) refs.add("R "+m.group(1)+" "+m.group(2)+m.group(3));
        }
        for (String d:desc) refs.add("D "+d);
        return prefix+raw.substring(0,start)+String.join("\n",refs)+"\n";
    }

    static Map<String,String> added(Fp.Delta delta) {
        Map<String,String> result=new LinkedHashMap<>();
        for (Fp.DCls c:delta.classes) if(c.path!=null) {
            if(!c.name.startsWith("Lev/homeroutes/")) throw new IllegalArgumentException(c.name);
            result.put(c.path,String.join("\n",c.text));
        }
        return result;
    }

    public static void main(String[] args) throws Exception {
        File base=new File(args[0]);
        String text=Py.readText(base);
        String prefix=text.substring(0,text.indexOf("\nN ")+1);
        Fp.Delta old=Fp.read(base);
        String check=render(prefix,added(old),old.refD);
        if(!check.equals(text)){
            Files.write(Paths.get(args[2]+".control"),check.getBytes(StandardCharsets.UTF_8));
            throw new IllegalStateException("Baseline delta roundtrip failed");
        }
        System.out.println(base.getName()+" baseline delta reproduced byte-for-byte");
        Map<String,String> next=Main.readTree(new File(args[1]));
        for(Map.Entry<String,String> c:next.entrySet()) c.setValue(Smali.noNotes(c.getValue()));
        String output=render(prefix,next,old.refD);
        File dest=new File(args[2]);
        Py.writeText(dest,output);
        Map<String,String> delivered=added(Fp.read(dest));
        if(!delivered.equals(next))throw new IllegalStateException("Class mismatch");
        byte[] dex=Dex.assemble(delivered,17);
        if(!Dex.disassemble(dex,17).keySet().equals(next.keySet()))throw new IllegalStateException("DEX mismatch");
        for (String line : prefix.split("\n")) {
            Matcher m=Names.MREF.matcher(line);
            while(m.find()) if(m.group(1).startsWith("Lev/homeroutes/")) {
                String method=m.group(2)+m.group(3);
                String code=delivered.get(Main.pathOf(m.group(1)));
                if (code==null || !code.contains(".method public static "+method+"\n") &&
                        !code.contains(".method public static declared-synchronized "+method+"\n"))
                    throw new IllegalStateException("Missing hook "+method);
            }
        }
        System.out.println(delivered.size()+" added classes assembled and reread at API 17");
    }
}
