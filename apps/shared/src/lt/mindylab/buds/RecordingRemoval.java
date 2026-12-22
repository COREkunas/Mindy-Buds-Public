package lt.mindylab.buds;

import java.io.*;
import java.nio.file.*;
import java.util.*;
import org.json.JSONObject;

/** Only committed library IDs from the confirmation snapshot can be removed. */
public final class RecordingRemoval {
    private RecordingRemoval(){}
    private static File child(File parent,String name)throws IOException{
        File f=new File(parent,name);
        Checks.require(!Files.isSymbolicLink(f.toPath())&&f.getCanonicalFile().equals(f),AppText.t("Unsafe file path.","Nesaugus failo kelias."));
        return f;
    }
    private static void removeFolder(File dir)throws IOException{
        // Never follow symbolic links, including links inside the jobs directory.
        Files.walkFileTree(dir.toPath(),new SimpleFileVisitor<Path>(){
            @Override public FileVisitResult visitFile(Path file,java.nio.file.attribute.BasicFileAttributes attrs)throws IOException{
                Files.delete(file);return FileVisitResult.CONTINUE;
            }
            @Override public FileVisitResult postVisitDirectory(Path folder,IOException error)throws IOException{
                if(error!=null)throw error;
                Files.delete(folder);return FileVisitResult.CONTINUE;
            }
        });
    }
    private static String key(File report)throws Exception{
        JSONObject data=Checks.json(report,65536);
        return data.getLong("session")+"-"+Checks.hash(data.getString("wavSha256"));
    }
    public static synchronized Set<String> remove(RecordingLibrary library, File sessions,
            Collection<RecordingLibrary.Recording> confirmed)throws Exception{
        Map<String,RecordingLibrary.Recording> live=new HashMap<>();
        Map<String,Integer> references=new HashMap<>();
        Map<String,String> byId=new HashMap<>();
        for(RecordingLibrary.Recording r:library.list()){
            live.put(r.id,r);
            if(!"imported-bca".equals(r.origin))continue;
            File report=child(r.folder,"capture.json");
            if(report.isFile()){
                String k=key(report);
                Checks.require(k.endsWith("-"+r.sourceHash),AppText.t("Recording data changed.","Pasikeitė garso įrašo duomenys."));
                byId.put(r.id,k);
                references.put(k,references.getOrDefault(k,0)+1);
            }
        }
        Map<String,File> linked=new HashMap<>();
        if(sessions!=null&&!byId.isEmpty()){
            File base=sessions.getCanonicalFile();
            File[] files=base.listFiles();
            Checks.require(files!=null,AppText.t("Couldn’t access recording storage.","Nepavyko pasiekti įrašų saugyklos."));
            for(File folder:files){
                if(!folder.getName().matches("[0-9a-f-]{36}")||!folder.isDirectory()||Files.isSymbolicLink(folder.toPath()))continue;
                File report=child(child(folder,"wav"),"capture.json");
                if(!report.isFile())continue;
                String k;
                try{k=key(report);}catch(Exception invalid){continue;}
                if(!references.containsKey(k))continue;
                Checks.require(!linked.containsKey(k),AppText.t("Multiple sessions found for the same recording.","Rastos kelios to paties įrašo sesijos."));
                linked.put(k,folder);
            }
        }
        Set<String> removed=new HashSet<>();
        for(RecordingLibrary.Recording expected:confirmed){
            RecordingLibrary.Recording r=live.get(expected.id);
            Checks.require(r!=null&&r.folder.equals(expected.folder)&&r.sourceHash.equals(expected.sourceHash)
                &&r.createdAt==expected.createdAt&&!removed.contains(r.id),AppText.t("Recording list changed.","Įrašų sąrašas pasikeitė."));
        }
        for(RecordingLibrary.Recording expected:confirmed){
            RecordingLibrary.Recording r=live.get(expected.id);
            if(removed.contains(r.id))continue;
            File folder=child(library.root,Checks.id(r.id));
            String k=byId.get(r.id);
            if(k!=null&&references.get(k)==1&&linked.containsKey(k)){
                File session=linked.get(k),wav=child(session,"wav");
                Checks.require(key(child(wav,"capture.json")).equals(k),AppText.t("Session data changed.","Pasikeitė sesijos duomenys."));
                for(String f:new String[]{"call.wav","call-partial.wav","local.wav","remote.wav"})
                    Files.deleteIfExists(child(wav,f).toPath());
                for(String f:new String[]{"capture.bca","wire.rx.bin"})
                    Files.deleteIfExists(child(session,f).toPath());
            }
            removeFolder(folder);
            removed.add(r.id);
            if(k!=null)references.put(k,references.get(k)-1);
        }
        return removed;
    }
}