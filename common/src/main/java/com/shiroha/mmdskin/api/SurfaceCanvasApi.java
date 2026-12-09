package com.shiroha.mmdskin.api;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonParser;
import com.shiroha.mmdskin.surface.Decal;
import com.shiroha.mmdskin.surface.SurfaceCanvasGrid;
import com.shiroha.mmdskin.surface.SurfaceCanvasSavedData;
import java.util.ArrayList;
import java.util.List;
import java.util.function.BiConsumer;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.material.Fluid;
import net.minecraft.world.level.material.Fluids;

/** Server-authoritative API for persistent rest-space surface canvases. */
public final class SurfaceCanvasApi {
    public static final int CHANNEL_DIRT=1, CHANNEL_BLOOD=2, CHANNEL_HEAT=4, CHANNEL_SOOT=8, CHANNEL_PAINT=16;
    public static final int BRUSH_SOFT=0, BRUSH_SPLATTER=1, BRUSH_DRIP=2, BRUSH_PEN=3, BRUSH_SPONGE=4;
    private static final int BRUSH_LIQUID=5;
    public static final int DECAL_CUT=1, DECAL_BRUISE=2, DECAL_BURN=3, DECAL_PUNCTURE=4, DECAL_BANDAGE=5;
    private static BiConsumer<LivingEntity, Update> transport = (entity, update) -> {};

    private SurfaceCanvasApi() {}

    public static void bindTransport(BiConsumer<LivingEntity, Update> sender) { transport = sender == null ? (e,u) -> {} : sender; }

    public static CompoundTag snapshot(LivingEntity entity, String model) {
        return valid(entity, model, "*") ? SurfaceCanvasSavedData.get(entity.getServer()).snapshot(entity.getUUID(), model) : new CompoundTag();
    }
    public static List<String> models(LivingEntity entity) {
        return valid(entity, "default", "*") ? SurfaceCanvasSavedData.get(entity.getServer()).models(entity.getUUID()) : List.of();
    }

    public static StrokeResult stampMask(LivingEntity entity,String model,String material,int channel,int brush,
            double ax,double ay,double az,double bx,double by,double bz,double radius,double strength,int seed) {
        if (!valid(entity,model,material) || channel == CHANNEL_HEAT) return empty();
        var result = grid(entity,model,true).stamp(material,channel,brush,ax,ay,az,bx,by,bz,radius,strength,0,seed);
        if (result.replaced()) changed(entity, model, Update.FULL_SYNC);
        else if (result.hitAny()) strokeUpdate(entity,model,stroke(material,channel,brush,ax,ay,az,bx,by,bz,radius,strength,0,seed));
        return convert(result);
    }
    public static StrokeResult eraseMask(LivingEntity entity,String model,String material,int channelMask,int brush,
            double ax,double ay,double az,double bx,double by,double bz,double radius,double strength,int seed) {
        if (!valid(entity,model,material)) return empty();
        var canvas = grid(entity,model,false);
        if (canvas == null) return empty();
        var result=canvas.erase(material,channelMask,brush,ax,ay,az,bx,by,bz,radius,strength,seed);
        var erasers=new java.util.ArrayList<CompoundTag>();
        boolean compacted=false;
        for (int channel : new int[]{1,2,8,16}) if ((result.affectedChannels() & channel) != 0) {
            CompoundTag erase=stroke(material,channel,brush,ax,ay,az,bx,by,bz,radius,strength,0,seed);
            erase.putInt("op",channel==CHANNEL_PAINT?3:4);
            compacted|=canvas.recordOperation(new SurfaceCanvasGrid.Stroke(material,channel,brush,ax,ay,az,bx,by,bz,radius,strength,0,seed,erase.getInt("op")));
            erasers.add(erase);
        }
        // A compaction dropped invisible strokes; resend the shorter history instead of appending to the old one.
        if (compacted) changed(entity,model,Update.FULL_SYNC);
        else for (CompoundTag erase : erasers) strokeUpdate(entity,model,erase);
        return convert(result);
    }
    public static StrokeResult stampPaint(LivingEntity entity,String model,String material,int brush,
            double ax,double ay,double az,double bx,double by,double bz,double radius,double strength,int rgb,int seed) {
        if(!valid(entity,model,material))return empty();
        var result=grid(entity,model,true).stamp(material,CHANNEL_PAINT,brush,ax,ay,az,bx,by,bz,radius,strength,rgb,seed);
        if (result.replaced()) changed(entity, model, Update.FULL_SYNC);
        else if (result.hitAny()) strokeUpdate(entity,model,stroke(material,CHANNEL_PAINT,brush,ax,ay,az,bx,by,bz,radius,strength,rgb,seed));
        return convert(result);
    }

    /** Writes the temporary film separately from the dry pigment. Only pigment is saved. */
    public static StrokeResult stampFluid(LivingEntity entity, String model, String material, String fluid,
            double ax, double ay, double az, double bx, double by, double bz, double radius, int rgb, double residue, int seed) {
        if (!valid(entity, model, material) || "*".equals(material) || !Double.isFinite(radius) || radius <= 0
                || !Double.isFinite(ax) || !Double.isFinite(ay) || !Double.isFinite(az)
                || !Double.isFinite(bx) || !Double.isFinite(by) || !Double.isFinite(bz)
                || fluid == null || ResourceLocation.tryParse(fluid) == null) return empty();
        StrokeResult result = residue > 0 ? stampPaint(entity, model, material, BRUSH_LIQUID,
                ax, ay, az, bx, by, bz, Math.min(.45, radius), Math.min(.16, residue), rgb, seed) : empty();
        CompoundTag wet = stroke(material, 16, BRUSH_LIQUID, ax, ay, az, bx, by, bz, Math.min(radius, 1), .56, rgb, seed);
        wet.putInt("op", 5);
        wet.putString("fluid", fluid);
        wet.putLong("tick", entity.level().getGameTime());
        transport.accept(entity, new Update(Update.STROKE, model, material, wet, 0, 0, 0, 0, 0));
        return result;
    }

    /** Server-safe pigment color for a liquid whose sprite is resolved on the client. */
    public static int fluidPigment(Fluid fluid) {
        if (fluid == null) return 0xb6ac9c;
        if (fluid.isSame(Fluids.WATER)) return 0x5488be;
        if (fluid.isSame(Fluids.LAVA)) return 0xed691a;
        int color = fluid.defaultFluidState().createLegacyBlock()
                .getMapColor(EmptyBlockGetter.INSTANCE, BlockPos.ZERO).col;
        return color == 0 ? 0xb6ac9c : color;
    }
    public static StrokeResult depositAmbientDirt(LivingEntity entity,String model,double yMin,double yMax,double amount,int seed) {
        if(!valid(entity,model,"*"))return empty(); var grid=grid(entity,model,true); grid.deposit(yMin,yMax,amount,false);
        ambientUpdate(entity,model,yMin,yMax,amount,seed); return new StrokeResult(true,0,0,0,grid.coverage(1),grid.coverage(2),grid.coverage(16),0);
    }
    public static StrokeResult setAmbientDirt(LivingEntity entity,String model,double yMin,double yMax,double amount,int seed) {
        if(!valid(entity,model,"*"))return empty(); var grid=grid(entity,model,true); grid.deposit(yMin,yMax,amount,true);
        ambientUpdate(entity,model,yMin,yMax,amount,seed); return new StrokeResult(true,0,0,0,grid.coverage(1),grid.coverage(2),grid.coverage(16),0);
    }
    public static void setDecals(LivingEntity entity,String model,List<Decal> decals) {
        if(!valid(entity,model,"*"))return; grid(entity,model,true).setDecals(decals == null ? List.of() : decals.stream().limit(24).toList());
        changed(entity,model,Update.SET_DECALS);
    }
    public static void setDecalsJson(LivingEntity entity,String model,String decalsJson) {
        ArrayList<Decal> decals=new ArrayList<>();
        try {
            JsonArray array=JsonParser.parseString(decalsJson).getAsJsonArray();
            for(JsonElement element:array) { if(decals.size()>=24)break; var o=element.getAsJsonObject();
                decals.add(new Decal(o.get("material").getAsString(),o.get("style").getAsInt(),o.get("x").getAsDouble(),
                        o.get("y").getAsDouble(),o.get("z").getAsDouble(),o.get("rx").getAsDouble(),o.get("ry").getAsDouble(),
                        o.get("rz").getAsDouble(),o.get("rgb").getAsInt(),o.get("opacity").getAsDouble(),
                        o.get("jagged").getAsDouble(),o.get("seed").getAsInt()));
            }
        } catch (RuntimeException ignored) { return; }
        setDecals(entity,model,decals);
    }
    public static void stampHeat(LivingEntity entity,String model,String material,double x,double y,double z,double radius,double strength) {
        if(valid(entity,model,material)) transport.accept(entity,new Update(Update.HEAT,model,material,null,x,y,z,radius,strength));
    }
    public static void clearChannels(LivingEntity entity,String model,int channelMask) {
        if(!valid(entity,model,"*"))return; var grid=grid(entity,model,false); if(grid==null)return;
        grid.clear(channelMask); SurfaceCanvasSavedData data=SurfaceCanvasSavedData.get(entity.getServer()); data.setDirty();
        transport.accept(entity,new Update(Update.CLEAR,model,"*",data.snapshot(entity.getUUID(),model),channelMask,0,0,0,0));
    }
    public static float channelCoverage(LivingEntity entity,String model,int channel) {
        var grid=grid(entity,model,false); return grid==null?0:grid.coverage(channel);
    }
    public static float sampleChannel(LivingEntity entity,String model,int channel,double x,double y,double z,double radius) {
        var grid=grid(entity,model,false); return grid==null?0:grid.sample(channel,x,y,z,radius);
    }
    public static boolean hasContent(LivingEntity entity,String model) { var g=grid(entity,model,false); return g!=null&&g.hasContent(); }

    private static boolean valid(LivingEntity e,String model,String material) {
        return e!=null&&!e.level().isClientSide()&&!e.isRemoved()&&e.level() instanceof ServerLevel
                &&model!=null&&!model.isBlank()&&material!=null&&!material.isBlank();
    }
    private static SurfaceCanvasGrid grid(LivingEntity entity,String model,boolean create) {
        if(!valid(entity,model,"*"))return null;
        return SurfaceCanvasSavedData.get(entity.getServer()).grid(entity.getUUID(),model,create);
    }
    private static void changed(LivingEntity e,String model,int kind) {
        SurfaceCanvasSavedData data=SurfaceCanvasSavedData.get(e.getServer()); data.setDirty();
        transport.accept(e,new Update(kind,model,"*",data.snapshot(e.getUUID(),model),0,0,0,0,0));
    }
    private static void ambientUpdate(LivingEntity e,String model,double yMin,double yMax,double amount,int seed) {
        SurfaceCanvasSavedData data=SurfaceCanvasSavedData.get(e.getServer()); data.setDirty();
        CompoundTag stamp=new CompoundTag(); stamp.putString("m","*"); stamp.putInt("c",CHANNEL_DIRT); stamp.putInt("op",1);
        stamp.putDouble("y0",yMin); stamp.putDouble("y1",yMax); stamp.putDouble("s",amount); stamp.putFloat("strength",(float)amount); stamp.putInt("seed",seed);
        data.grid(e.getUUID(),model,true).recordOperation(new SurfaceCanvasGrid.Stroke("*",CHANNEL_DIRT,BRUSH_SOFT,0,yMin,0,0,yMax,0,1,amount,0,seed,1)); data.setDirty();
        transport.accept(e,new Update(Update.STROKE,model,"*",stamp,0,0,0,0,0));
    }
    private static CompoundTag stroke(String material,int channel,int brush,double ax,double ay,double az,double bx,double by,double bz,double radius,double strength,int rgb,int seed) {
        CompoundTag tag=new CompoundTag();tag.putString("m",material);tag.putInt("c",channel);tag.putInt("b",brush);
        tag.putDouble("ax",ax);tag.putDouble("ay",ay);tag.putDouble("az",az);tag.putDouble("bx",bx);tag.putDouble("by",by);tag.putDouble("bz",bz);
        tag.putDouble("r",radius);tag.putDouble("s",strength);tag.putFloat("strength",(float)strength);tag.putInt("rgb",rgb);tag.putInt("seed",seed);return tag;
    }
    private static void strokeUpdate(LivingEntity e,String model,CompoundTag stamp) {
        SurfaceCanvasSavedData data=SurfaceCanvasSavedData.get(e.getServer());data.setDirty();
        transport.accept(e,new Update(Update.STROKE,model,stamp.getString("m"),stamp,0,0,0,0,0));
    }
    private static StrokeResult convert(SurfaceCanvasGrid.StrokeResult r) {
        return new StrokeResult(r.hitAny(),r.removedDirt(),r.removedBlood(),r.removedPaint(),r.dirtCoverage(),r.bloodCoverage(),r.paintCoverage(),r.removedPaintRgb());
    }
    private static StrokeResult empty() { return new StrokeResult(false,0,0,0,0,0,0,0); }
    public record StrokeResult(boolean hitAny,float removedDirt,float removedBlood,float removedPaint,
                               float dirtCoverage,float bloodCoverage,float paintCoverage,int removedPaintRgb) {}
    public record Update(int kind,String model,String material,CompoundTag snapshot,double x,double y,double z,double radius,double strength) {
        public static final int FULL_SYNC=0, STROKE=1, SET_DECALS=2, CLEAR=3, HEAT=4;
    }
}
