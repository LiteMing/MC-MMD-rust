package com.shiroha.mmdskin.semantics;

import static org.junit.jupiter.api.Assertions.*;
import com.google.gson.JsonParser;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class PmxSemanticSummaryExtractorTest {
    @TempDir Path temp;

    @Test void readsPmx20Utf16AndPmx21Utf8AndKeepsHashStable() throws Exception {
        Path utf16=temp.resolve("one.pmx"), utf8=temp.resolve("two.pmx");
        Files.write(utf16, emptyPmx(2.0f,0)); Files.write(utf8,emptyPmx(2.1f,1));
        var first=JsonParser.parseString(PmxSemanticSummaryExtractor.extract(utf16,"one")).getAsJsonObject();
        var second=JsonParser.parseString(PmxSemanticSummaryExtractor.extract(utf8,"two")).getAsJsonObject();
        assertEquals(64,first.get("pmxSha256").getAsString().length());
        assertEquals(PmxSemanticSummaryExtractor.hashPmx(utf16),first.get("pmxSha256").getAsString());
        assertEquals("测试",second.get("modelName").getAsString());
        assertTrue(PmxSemanticSummaryExtractor.extract(utf16,"one").getBytes(StandardCharsets.UTF_8).length<=12_000);
    }

    private static byte[] emptyPmx(float version,int encoding)throws Exception{
        var bytes=new ByteArrayOutputStream();var out=new DataOutputStream(bytes);le32(out,0x20584d50);leFloat(out,version);out.writeByte(8);out.writeByte(encoding);out.writeByte(0);for(int i=0;i<6;i++)out.writeByte(1);
        string(out,"测试",encoding);string(out,"Test",encoding);string(out,"comment omitted",encoding);string(out,"comment",encoding);
        for(int i=0;i<6;i++)le32(out,0);
        return bytes.toByteArray();
    }
    private static void string(DataOutputStream out,String value,int encoding)throws Exception{byte[] data=value.getBytes(encoding==0?StandardCharsets.UTF_16LE:StandardCharsets.UTF_8);le32(out,data.length);out.write(data);}
    private static void le32(DataOutputStream out,int value)throws Exception{out.writeInt(Integer.reverseBytes(value));}
    private static void leFloat(DataOutputStream out,float value)throws Exception{le32(out,Float.floatToIntBits(value));}
}
