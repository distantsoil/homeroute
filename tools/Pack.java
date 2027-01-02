// Copyright 2026 distantsoil
// SPDX-License-Identifier: AGPL-3.0-only
package porter;

import java.io.File;
import java.util.Map;
import java.util.LinkedHashMap;

/** Uses the installed Porter's own fingerprint/delta writer and porter as a build gate. */
public final class Pack {
    public static void main(String[] args) throws Exception {
        if (args.length == 5 && args[0].equals("replay")) {
            // The upstream delta can retain baksmali constant notes; Porter handles both forms.
            Map<String,String> stock = Main.readTree(new File(args[1]));
            Map<String,Smali.Cls> reference = Tree.of(Main.unzipTree(new File(args[3])));
            Main.writeTree(new File(args[4]), port(reference, stock, new File(args[2])));
            return;
        }
        if (args.length != 5 && args.length != 6)
            throw new IllegalArgumentException("stock patched pack app apk [installed-tree]");
        Map<String,String> stock=Main.readTree(new File(args[0]));
        Map<String,String> patched=Main.readTree(new File(args[1]));
        for(Map.Entry<String,String> entry:stock.entrySet()) entry.setValue(Smali.noNotes(entry.getValue()));
        for(Map.Entry<String,String> entry:patched.entrySet()) entry.setValue(Smali.noNotes(entry.getValue()));
        File pack=new File(args[2]); String app=args[3];
        Fp.write(pack,app,stock,patched);
        StringBuilder resources=new StringBuilder();
        for(Map.Entry<String,String> entry:Arsc.resIds(new File(args[4])).entrySet())
            resources.append(entry.getKey()).append(' ').append(entry.getValue()).append('\n');
        Py.writeText(new File(pack,"ref/"+app+".res"),resources.toString());
        Map<String,String> target=args.length == 6 ? Main.readTree(new File(args[5])) : stock;
        for(Map.Entry<String,String> entry:target.entrySet()) entry.setValue(Smali.noNotes(entry.getValue()));
        Map<String,Smali.Cls> reference=Smali.fromTexts(Fp.tree(Smali.fromTexts(stock)));
        Dex.assemble(port(reference, target, new File(pack,"delta/"+app+".delta")),17);
        System.out.println(app+": "+(args.length == 6 ? "base stack" : "stock firmware")
            +" fingerprint port and API-17 assembly passed");
    }

    private static Map<String,String> port(Map<String,Smali.Cls> reference, Map<String,String> target, File patch) throws Exception {
        Fp.Delta delta=Fp.read(patch);
        Port.Result result=Fp.port(reference,delta,Smali.fromTexts(target),new LinkedHashMap<String,String>(),
            new Names(new LinkedHashMap<String,String>(),new LinkedHashMap<String,String>(),new LinkedHashMap<String,String>()));
        if(!result.conflicts.isEmpty()) throw new IllegalStateException(patch+": "+result.conflicts);
        Map<String,String> assembled=new LinkedHashMap<String,String>(target);
        assembled.putAll(result.files);
        return assembled;
    }
}
