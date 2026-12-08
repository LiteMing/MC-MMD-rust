package com.shiroha.mmdskin.semantics;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.shiroha.mmdskin.player.render.HumanoidBoneAliases;
import java.io.BufferedInputStream;
import java.io.DataInputStream;
import java.io.EOFException;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;

/** Streaming, headless PMX 2.0/2.1 metadata extraction. */
public final class PmxSemanticSummaryExtractor {
    private static final long MAX_FILE = 128L * 1024 * 1024;
    private static final int MAX_JSON = 12_000;
    private static final ConcurrentHashMap<Path, StampHash> HASHES = new ConcurrentHashMap<>();
    private static final Gson GSON = new GsonBuilder().disableHtmlEscaping().create();
    private PmxSemanticSummaryExtractor() {}
    private record StampHash(long size, long modified, String hash) {}

    public static String hashPmx(Path path) throws IOException {
        Path key = path.toAbsolutePath().normalize(); long size = Files.size(key), modified = Files.getLastModifiedTime(key).toMillis();
        StampHash old = HASHES.get(key); if (old != null && old.size == size && old.modified == modified) return old.hash;
        String hash = digest(key); if (HASHES.size() > 512) HASHES.clear(); HASHES.put(key, new StampHash(size, modified, hash)); return hash;
    }
    public static String extract(Path pmxPath, String modelId) throws IOException {
        if (!Files.isRegularFile(pmxPath)) throw new IOException("PMX file is missing");
        if (Files.size(pmxPath) > MAX_FILE) throw new IOException("PMX exceeds 128 MB");
        try (var in = new PmxReader(pmxPath)) {
            if (in.i32() != 0x20584d50) throw new IOException("Not a PMX file");
            float version = in.f32(); if (version < 2.0f || version > 2.1f) throw new IOException("Unsupported PMX version");
            int globals = in.u8(); if (globals < 8 || globals > 64) throw new IOException("Invalid PMX globals");
            int encoding = in.u8(), uvCount = in.u8(); in.vertexWidth = width(in.u8()); in.textureWidth = width(in.u8());
            in.materialWidth = width(in.u8()); in.boneWidth = width(in.u8()); in.morphWidth = width(in.u8()); in.rigidWidth = width(in.u8());
            if (encoding > 1 || uvCount > 4) throw new IOException("Invalid PMX settings"); in.encoding = encoding == 0 ? StandardCharsets.UTF_16LE : StandardCharsets.UTF_8;
            in.skip(globals - 8); String modelName = in.string(), modelNameEn = in.string(); in.string(); in.string();
            JsonObject root = new JsonObject(); root.addProperty("schemaVersion", 1); root.addProperty("modelId", clean(modelId));
            root.addProperty("modelName", clean(modelName)); root.addProperty("modelNameEn", clean(modelNameEn));
            List<float[]> positions = new ArrayList<>(); List<int[]> vertexBones = new ArrayList<>();
            int vertices = in.count(2_000_000); for (int i=0;i<vertices;i++) { float x=in.f32(), y=in.f32(), z=-in.f32(); positions.add(new float[]{x,y,z}); in.skip(12L+16L*uvCount); int wt=in.u8(); int[] bones=new int[4]; switch(wt) {
                case 0 -> bones[0]=in.index(in.boneWidth); case 1 -> {bones[0]=in.index(in.boneWidth);bones[1]=in.index(in.boneWidth);in.skip(4);} case 2,4 -> {for(int j=0;j<4;j++)bones[j]=in.index(in.boneWidth);in.skip(wt==4?40:16);} case 3 -> {bones[0]=in.index(in.boneWidth);bones[1]=in.index(in.boneWidth);in.skip(36);} default -> throw new IOException("Invalid PMX weight type"); } vertexBones.add(bones); in.skip(4); }
            int faceIndexCount=in.count(12_000_000); List<Integer> faces=new ArrayList<>(Math.min(faceIndexCount,3_000_000)); for(int i=0;i<faceIndexCount;i++) faces.add(in.vertexIndex());
            int textureCount=in.count(16384); List<String> textures=new ArrayList<>(); for(int i=0;i<textureCount;i++) textures.add(basename(clean(in.string())));
            JsonArray materials=new JsonArray(); int materialCount=in.count(8192); int faceOffset=0; Map<String,Integer> duplicateNames=new HashMap<>();
            for(int i=0;i<materialCount;i++) { String name=clean(in.string()), en=clean(in.string()); int dup=duplicateNames.merge(name,1,Integer::sum); in.skip(65); int tex=in.index(in.textureWidth); in.index(in.textureWidth); int toon=in.u8(); if(toon==0)in.index(in.textureWidth);else in.u8(); in.string(); int count=in.count(12_000_000); JsonObject m=new JsonObject(); m.addProperty("name",name);m.addProperty("nameEn",en);m.addProperty("texture",tex>=0&&tex<textures.size()?textures.get(tex):""); if(dup>1)m.addProperty("duplicate",dup); float minY=Float.POSITIVE_INFINITY,maxY=Float.NEGATIVE_INFINITY,cx=0,cz=0;int n=0; for(int f=faceOffset;f+2<faceOffset+count&&f+2<faces.size();f+=3)for(int k=0;k<3;k++){int vi=faces.get(f+k);if(vi>=0&&vi<positions.size()){float[] p=positions.get(vi);minY=Math.min(minY,p[1]);maxY=Math.max(maxY,p[1]);cx+=p[0];cz+=p[2];n++;}} if(n>0){m.addProperty("minY",minY);m.addProperty("maxY",maxY);m.addProperty("cx",cx/n);m.addProperty("cz",cz/n);} m.addProperty("faceVertexCount",count); materials.add(m); faceOffset+=count; }
            List<String> boneNames=new ArrayList<>(); List<Integer> parents=new ArrayList<>(); List<float[]> bonePositions=new ArrayList<>(); int boneCount=in.count(65536);
            for(int i=0;i<boneCount;i++){String name=clean(in.string()),en=clean(in.string());boneNames.add(name);float x=in.f32(),y=in.f32(),z=-in.f32();bonePositions.add(new float[]{x,y,z});int parent=in.index(in.boneWidth);parents.add(parent);in.i32();int flags=in.u16();if((flags&1)!=0)in.index(in.boneWidth);else in.skip(12);if((flags&0x0100)!=0){in.index(in.boneWidth);in.f32();}if((flags&0x0200)!=0){in.index(in.boneWidth);in.f32();}if((flags&0x0400)!=0)in.skip(12);if((flags&0x0800)!=0)in.skip(24);if((flags&0x2000)!=0)in.skip(4);
                if((flags&0x20)!=0){in.index(in.boneWidth);int loops=in.i32();in.f32();int links=in.count(65536);for(int l=0;l<links;l++){in.index(in.boneWidth);if(in.u8()==1)in.skip(24);}}}
            // Use the same alias index as render-time fallback, then expose missing canonical slots.
            HumanoidBoneAliases aliases=new HumanoidBoneAliases(boneNames); JsonObject humanoid=new JsonObject();JsonArray unresolved=new JsonArray();
            String[] requested={"head","neck","spine","chest","upperchest","hips","leftshoulder","rightshoulder","leftupperarm","rightupperarm","leftlowerarm","rightlowerarm","lefthand","righthand","leftupperleg","rightupperleg","leftlowerleg","rightlowerleg","leftfoot","rightfoot","lefttoes","righttoes","lefteye","righteye"};
            java.util.Set<String> standardNames=new java.util.HashSet<>();
            for(int i=0;i<requested.length;i++){String found=aliases.resolve(requested[i]);HumanoidJoint joint=HumanoidJoint.values()[i];if(found==null)unresolved.add(joint.name());else{humanoid.addProperty(joint.name(),found);standardNames.add(found);}}
            JsonArray boneChains=buildChains(boneNames,parents,bonePositions,standardNames);
            JsonArray morphs=parseMorphs(in); root.addProperty("pmxSha256",hashPmx(pmxPath));root.add("humanoidBones",humanoid);root.add("unresolvedJoints",unresolved);root.add("boneChains",boneChains);root.add("materials",materials);root.add("morphs",morphs);
            trimToLimit(root); return GSON.toJson(root);
        } catch (EOFException e) { throw new IOException("Truncated PMX file",e); }
    }
    private static JsonArray parseMorphs(PmxReader in)throws IOException{JsonArray out=new JsonArray();int count=in.count(65536);for(int i=0;i<count;i++){String name=clean(in.string()),en=clean(in.string());int panel=in.u8(),kind=in.u8(),n=in.count(2_000_000);JsonObject m=new JsonObject();m.addProperty("name",name);m.addProperty("nameEn",en);m.addProperty("panel",panel);m.addProperty("kind",kind);if(kind==8&&n>0){int index=in.index(in.materialWidth),op=in.u8();in.skip(12);float alpha=in.f32();in.skip(96);m.addProperty("materialIndex",index);m.addProperty("op",op);m.addProperty("effectiveAlphaDelta",op==0?alpha-1.0f:alpha);in.skip((long)(n-1)*(in.materialWidth+1+112));}else{skipMorph(in,kind,n);}out.add(m);}return out;}
    private static void skipMorph(PmxReader in,int kind,int n)throws IOException{long size=switch(kind){case 0->in.morphWidth+4;case 1->in.vertexWidth+12;case 2->in.boneWidth+52;case 3,4,5,6,7->in.vertexWidth+16;case 8->in.materialWidth+1+112;case 9->in.morphWidth+4;case 10->in.rigidWidth+1+24;default->throw new IOException("Invalid PMX morph kind");};in.skip(size*n);}
    private static JsonArray buildChains(List<String> names,List<Integer> parents,List<float[]> positions,java.util.Set<String> standard){Map<String,List<Integer>> grouped=new java.util.LinkedHashMap<>();for(int i=0;i<names.size();i++){if(standard.contains(names.get(i)))continue;String prefix=names.get(i).replaceFirst("[0-9０-９]+$", "");int parent=parents.get(i);String key=prefix+"\u0000"+parent;grouped.computeIfAbsent(key,k->new ArrayList<>()).add(i);}JsonArray out=new JsonArray();for(var entry:grouped.entrySet()){List<Integer> indices=entry.getValue();int first=indices.get(0);String prefix=names.get(first).replaceFirst("[0-9０-９]+$", "");float x=0,y=0,z=0;JsonArray samples=new JsonArray();for(int index:indices){float[] p=positions.get(index);x+=p[0];y+=p[1];z+=p[2];if(samples.size()<3)samples.add(names.get(index));}JsonObject item=new JsonObject();item.addProperty("prefix",clean(prefix));item.addProperty("count",indices.size());int parentIndex=parents.get(first);item.addProperty("parent",parentIndex>=0&&parentIndex<names.size()?clean(names.get(parentIndex)):"");item.add("sample",samples);JsonArray center=new JsonArray();center.add(x/indices.size());center.add(y/indices.size());center.add(z/indices.size());item.add("center",center);out.add(item);}return out;}
    private static void trimToLimit(JsonObject root){byte[] bytes=GSON.toJson(root).getBytes(StandardCharsets.UTF_8);for(String key:List.of("morphs","boneChains","materials")){JsonArray array=root.getAsJsonArray(key);while(bytes.length>MAX_JSON&&!array.isEmpty()){array.remove(array.size()-1);bytes=GSON.toJson(root).getBytes(StandardCharsets.UTF_8);}}if(bytes.length>MAX_JSON){root.add("materials",new JsonArray());root.add("morphs",new JsonArray());root.add("boneChains",new JsonArray());}if(GSON.toJson(root).getBytes(StandardCharsets.UTF_8).length>MAX_JSON)throw new IllegalStateException("Unable to fit PMX summary within byte limit");}
    private static String clean(String value){String s=value==null?"":value.replaceAll("[\\p{Cntrl}]","");return s.length()>80?s.substring(0,80):s;}
    private static String basename(String s){String v=s.replace('\\','/');return v.substring(v.lastIndexOf('/')+1);}
    private static int width(int v)throws IOException{if(v==1||v==2||v==4)return v;throw new IOException("Invalid PMX index width");}
    private static String digest(Path p)throws IOException{try{MessageDigest md=MessageDigest.getInstance("SHA-256");try(var in=new DigestInputStream(new BufferedInputStream(Files.newInputStream(p)),md)){byte[] b=new byte[16384];long n=0;for(int r;(r=in.read(b))!=-1;)if((n+=r)>MAX_FILE)throw new IOException("PMX exceeds 128 MB");}return HexFormat.of().formatHex(md.digest());}catch(NoSuchAlgorithmException e){throw new IllegalStateException(e);}}
    private static final class PmxReader implements AutoCloseable{final DataInputStream in;final MessageDigest digest;java.nio.charset.Charset encoding;int vertexWidth,textureWidth,materialWidth,boneWidth,morphWidth,rigidWidth;PmxReader(Path p)throws IOException{try{digest=MessageDigest.getInstance("SHA-256");}catch(Exception e){throw new IllegalStateException(e);}in=new DataInputStream(new BufferedInputStream(new DigestInputStream(Files.newInputStream(p),digest)));}int u8()throws IOException{return in.readUnsignedByte();}int u16()throws IOException{return Short.toUnsignedInt(Short.reverseBytes(in.readShort()));}int i32()throws IOException{return Integer.reverseBytes(in.readInt());}float f32()throws IOException{return Float.intBitsToFloat(i32());}int index(int w)throws IOException{return w==1?in.readByte():w==2?Short.reverseBytes(in.readShort()):i32();}int vertexIndex()throws IOException{return vertexWidth==1?u8():vertexWidth==2?u16():i32();}int count(int max)throws IOException{int n=i32();if(n<0||n>max)throw new IOException("Invalid PMX count: "+n);return n;}String string()throws IOException{int n=count(1_048_576);if((n&1)!=0&&encoding==StandardCharsets.UTF_16LE)throw new IOException("Invalid UTF-16 PMX string");byte[] b=in.readNBytes(n);if(b.length!=n)throw new EOFException();return new String(b,encoding);}void skip(long n)throws IOException{if(n<0)throw new IOException("Invalid PMX section size");in.skipNBytes(n);}String hash(){return HexFormat.of().formatHex(digest.digest());}public void close()throws IOException{in.close();}}
}
