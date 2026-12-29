package me.srmodport.worldpreview.mixin.client;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import me.srmodport.worldpreview.WorldPreview;
import me.srmodport.worldpreview.WorldPreviewClient;
import me.srmodport.worldpreview.WorldPreviewServer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.server.IntegratedServer;
import net.minecraft.network.Connection;
import net.minecraft.network.chat.Component;
import org.jetbrains.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(Minecraft.class)
public abstract class MinecraftMixin implements WorldPreviewClient {

    @Shadow
    @Nullable
    private IntegratedServer singleplayerServer;

    @Shadow
    @Nullable
    private Connection pendingConnection;

    @Override
    public void worldpreview$closePendingConnection() {
        if (this.pendingConnection != null) {
            this.pendingConnection.disconnect(Component.translatable("multiplayer.disconnect.generic"));
            this.pendingConnection = null;
        }
    }

    @Inject(method = "tick", at = @At("TAIL"))
    private void worldpreview$onEndClientTick(CallbackInfo ci) {
        WorldPreview.onClientTick((Minecraft) (Object) this);
    }

    @Inject(method = "doWorldLoad", at = @At("HEAD"))
    private void worldpreview$enterDoWorldLoad(CallbackInfo ci) {
        if (((Minecraft) (Object) this).isSameThread()) {
            WorldPreview.setInDoWorldLoad(true);
        }
    }

    @Inject(method = "doWorldLoad", at = @At("RETURN"))
    private void worldpreview$exitDoWorldLoad(CallbackInfo ci) {
        if (((Minecraft) (Object) this).isSameThread()) {
            WorldPreview.setInDoWorldLoad(false);
        }
    }

    @ModifyExpressionValue(
            method = "doWorldLoad",
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/minecraft/client/server/IntegratedServer;isReady()Z"
            )
    )
    private boolean worldpreview$exitWaitLoopIfKilled(boolean original) {
        if (original) {
            return true;
        }
        return ((Minecraft) (Object) this).isSameThread()
                && this.singleplayerServer instanceof WorldPreviewServer wpServer
                && wpServer.worldpreview$isKilled();
    }

    @Inject(
            method = "doWorldLoad",
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/minecraft/server/network/ServerConnectionListener;startMemoryChannel()Ljava/net/SocketAddress;"
            ),
            cancellable = true
    )
    private void worldpreview$abortDoWorldLoadIfKilled(CallbackInfo ci) {
        Minecraft mc = (Minecraft) (Object) this;
        if (!mc.isSameThread()) {
            return;
        }
        if (this.singleplayerServer instanceof WorldPreviewServer wpServer && wpServer.worldpreview$isKilled()) {
            WorldPreview.setInDoWorldLoad(false);
            WorldPreview.completeAbortedDoWorldLoad(mc);
            ci.cancel();
        }
    }
}
