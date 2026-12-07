package com.shiroha.mmdskin.player.runtime;

import com.shiroha.mmdskin.render.terrain.VisualTerrainCache;
import com.shiroha.mmdskin.render.terrain.WorldClothTerrain;
import com.shiroha.mmdskin.api.ModelStateApi;
import com.shiroha.mmdskin.player.animation.GesturePlayback;
import com.shiroha.mmdskin.player.animation.PlayerLocomotion;
import com.shiroha.mmdskin.player.render.CreativeFlightLean;
import com.shiroha.mmdskin.bridge.runtime.NativeMatrixPort;
import java.nio.ByteBuffer;
import java.util.List;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;

/** 文件职责：保存单个模型实例的动画层与手部矩阵状态。 */
public class EntityAnimState {
    public boolean phasedSleep;
    public long sleepAnimation;
    public float sleepDuration;
    public long sleepReferenceAnimation;
    public com.shiroha.mmdskin.render.entity.SleepRenderPlacement.Reference sleepReference;

    private static final NativeMatrixPort NOOP_MATRIX_PORT = new NativeMatrixPort() {
        @Override
        public long createMatrix() {
            return 0L;
        }

        @Override
        public void deleteMatrix(long matrixHandle) {
        }

        @Override
        public void populateHandMatrix(long modelHandle, long handMatrixHandle, boolean mainHand) {
        }

        @Override
        public boolean copyMatrixToBuffer(long matrixHandle, java.nio.ByteBuffer targetBuffer) {
            return false;
        }
    };

    public enum State {
        Idle("idle"), Walk("walk"), Sprint("sprint"), Air("air"),
        Jump("jump"), Land("land"), SneakWalk("sneakWalk"),
        OnClimbable("onClimbable"), OnClimbableUp("onClimbableUp"), OnClimbableDown("onClimbableDown"),
        Swim("swim"), Ride("ride"), Ridden("ridden"), Driven("driven"),
        Sleep("sleep"), Fly("fly"), ElytraFly("elytraFly"), Die("die"),
        SwingRight("swingRight"), SwingLeft("swingLeft"), ItemRight("itemRight"), ItemLeft("itemLeft"),
        HoldRight("carryRight"), HoldLeft("carryLeft"),
        Sneak("sneak"), OnHorse("onHorse"), Crawl("crawl"), LieDown("lieDown");

        public final String propertyName;

        State(String propertyName) {
            this.propertyName = propertyName;
        }
    }

    public enum AnimPhase { NONE, ENTERING, LOOPING, EXITING }

    public boolean playCustomAnim;
    public GesturePlayback gesture;
    public final float[] equipmentStow = {-1, -1};
    public final long[] equipmentStowTime = new long[2];
    public boolean playStageAnim;
    boolean stageTimelineDriven;
    public ModelStateApi.State scriptedModelState;
    public boolean scriptedAnimationPlaying;
    public long rightHandMat;
    public long leftHandMat;
    public State[] stateLayers;
    public ByteBuffer matBuffer;
    public AnimPhase[] layerPhases;
    public String[] layerAnimationKeys;
    public String[] layerGroupIds;
    public String[] layerExitStacks;
    public String[] layerLoopStacks;
    public boolean layer1BoneMaskSet;
    public boolean[] actionMasks = new boolean[4];
    public boolean actionMasksInitialized;
    public final PlayerLocomotion locomotion = new PlayerLocomotion();
    public final CreativeFlightLean flightLean = new CreativeFlightLean();
    public boolean ragdollAttempted;
    public String presentationAnimation;
    public int presentationClockTick;
    public String presentationMorph;
    public long lastWorldPreparedFrame = Long.MIN_VALUE;
    public WorldClothTerrain worldClothTerrain;
    public int lastSwingTime = -1;
    public int gaitTick = Integer.MIN_VALUE;
    public double gaitSide;
    public double gaitForward;
    @SuppressWarnings("unchecked")
    public final List<String>[] queuedSwings = (List<String>[]) new List<?>[4];
    public final Item[] heldItems = new Item[4];
    public final String[] holdAnimationKeys = new String[4];
    public final int[] holdPoseTick = new int[4];
    public final ItemStack[] holdStacks = new ItemStack[4];
    public final boolean[] holdBattle = new boolean[4];
    public final String[] fallbackHoldKeys = new String[4];
    public final float[] footIkPositions = new float[6];
    public final float[] footTerrainOffsets = new float[14];
    public final VisualTerrainCache.GroundHit footGroundHit =
            new VisualTerrainCache.GroundHit();
    public final float[] footAnchorYaw = new float[2];
    public final double[] footAnchorX = new double[2];
    public final double[] footAnchorZ = new double[2];
    public final boolean[] footInContact = new boolean[2];
    private final NativeMatrixPort matrixPort;

    public EntityAnimState(int layerCount, NativeMatrixPort matrixPort) {
        this.matrixPort = matrixPort != null ? matrixPort : NOOP_MATRIX_PORT;
        this.stateLayers = new State[layerCount];
        this.playCustomAnim = false;
        this.rightHandMat = this.matrixPort.createMatrix();
        this.leftHandMat = this.matrixPort.createMatrix();
        this.matBuffer = ByteBuffer.allocateDirect(64);
        this.layerPhases = new AnimPhase[layerCount];
        this.layerAnimationKeys = new String[layerCount];
        this.layerGroupIds = new String[layerCount];
        this.layerExitStacks = new String[layerCount];
        this.layerLoopStacks = new String[layerCount];
        for (int i = 0; i < layerCount; i++) {
            layerPhases[i] = AnimPhase.NONE;
        }
    }

    public void invalidateStateLayers() {
        locomotion.reset();
        flightLean.reset();
        lastSwingTime = -1;
        gaitTick = Integer.MIN_VALUE;
        gaitSide = 0;
        gaitForward = 0;
        footInContact[0] = false;
        footInContact[1] = false;
        for (int i = 0; i < stateLayers.length; i++) {
            stateLayers[i] = null;
            layerPhases[i] = AnimPhase.NONE;
            layerAnimationKeys[i] = null;
            layerGroupIds[i] = null;
            layerExitStacks[i] = null;
            layerLoopStacks[i] = null;
            if (i < queuedSwings.length) queuedSwings[i] = null;
        }
    }

    public void dispose() {
        if (rightHandMat != 0) {
            matrixPort.deleteMatrix(rightHandMat);
            rightHandMat = 0;
        }
        if (leftHandMat != 0) {
            matrixPort.deleteMatrix(leftHandMat);
            leftHandMat = 0;
        }
    }

    public static String getPropertyName(State state) {
        return state.propertyName;
    }
}
