package com.example.myfirstmod.client.mixin;

import com.example.myfirstmod.feature.zeusleap.ZeusLeapFeature;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.ScreenEffectRenderer;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.client.renderer.state.level.PlayerRenderState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ScreenEffectRenderer.class)
public class ExampleClientMixin {
	@Inject(at = @At("HEAD"), method = "submit")
	private void hideFireOverlay(float partialTick, SubmitNodeCollector collector,
			PlayerRenderState playerState, CameraRenderState cameraState,
			boolean hideGui, CallbackInfo info) {
		Minecraft minecraft = Minecraft.getInstance();
		if (minecraft.player != null && ZeusLeapFeature.isHoldingBlazeRod(minecraft.player)) {
			playerState.isOnFire = false;
		}
	}
}
