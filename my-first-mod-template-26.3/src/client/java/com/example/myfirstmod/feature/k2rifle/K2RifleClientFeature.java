package com.example.myfirstmod.feature.k2rifle;

import com.example.myfirstmod.MyFirstMod;
import com.example.myfirstmod.feature.k2rifle.K2RifleFeature.ControlAction;
import com.example.myfirstmod.feature.k2rifle.K2RifleFeature.ControlPayload;
import com.example.myfirstmod.feature.k2rifle.K2RifleFeature.RecoilPayload;
import com.example.myfirstmod.feature.k2rifle.K2RifleItem.FireMode;
import com.mojang.blaze3d.platform.InputConstants;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.item.ItemStack;

public final class K2RifleClientFeature {
	private static final KeyMapping.Category K2_CATEGORY =
			KeyMapping.Category.register(MyFirstMod.id("k2_rifle"));
	private static final KeyMapping RELOAD_KEY = KeyMappingHelper.registerKeyMapping(new KeyMapping(
			"key.my-first-mod.k2_reload",
			InputConstants.Type.KEYBOARD,
			InputConstants.KEY_R,
			K2_CATEGORY));
	private static final KeyMapping FIRE_MODE_KEY = KeyMappingHelper.registerKeyMapping(new KeyMapping(
			"key.my-first-mod.k2_fire_mode",
			InputConstants.Type.KEYBOARD,
			InputConstants.KEY_V,
			K2_CATEGORY));

	private static boolean initialized;
	private static boolean wasUseDown;

	private K2RifleClientFeature() {
	}

	public static void initialize() {
		if (initialized) {
			return;
		}
		initialized = true;

		ClientPlayNetworking.registerGlobalReceiver(RecoilPayload.TYPE,
				(payload, context) -> context.client().execute(() -> applyRecoil(context.player(), payload)));
		ClientTickEvents.END_CLIENT_TICK.register(K2RifleClientFeature::tickClient);
	}

	private static void applyRecoil(LocalPlayer player, RecoilPayload payload) {
		if (player == null || !player.isAlive()) {
			return;
		}
		float nextPitch = Math.clamp(player.getXRot() + payload.pitchKick(), -90.0F, 90.0F);
		float nextYaw = player.getYRot() + payload.yawKick();
		player.setXRot(nextPitch);
		player.setYRot(nextYaw);
	}

	private static void tickClient(Minecraft minecraft) {
		LocalPlayer player = minecraft.player;
		if (player == null || !minecraft.mouseHandler.isMouseGrabbed() || !player.isAlive()) {
			wasUseDown = false;
			drainKeyClicks();
			return;
		}

		ItemStack mainHand = player.getMainHandItem();
		if (!mainHand.is(K2RifleFeature.K2_RIFLE)) {
			wasUseDown = false;
			drainKeyClicks();
			return;
		}

		if (!ClientPlayNetworking.canSend(ControlPayload.TYPE)) {
			wasUseDown = false;
			drainKeyClicks();
			return;
		}

		while (RELOAD_KEY.consumeClick()) {
			sendControl(ControlAction.RELOAD);
		}
		while (FIRE_MODE_KEY.consumeClick()) {
			sendControl(ControlAction.CYCLE_MODE);
		}

		boolean isUseDown = minecraft.options.keyUse.isDown();
		if (isUseDown) {
			boolean freshPress = !wasUseDown;
			if (player.isShiftKeyDown()) {
				if (freshPress) {
					sendControl(ControlAction.CYCLE_MODE);
				}
			} else if (freshPress) {
				sendControl(ControlAction.TRIGGER_PRESS);
			} else if (K2RifleItem.getFireMode(mainHand) == FireMode.AUTO) {
				sendControl(ControlAction.TRIGGER_HOLD);
			}
		}
		wasUseDown = isUseDown;
	}

	private static void drainKeyClicks() {
		while (RELOAD_KEY.consumeClick()) {
			// Clear queued presses when not holding the K2 rifle.
		}
		while (FIRE_MODE_KEY.consumeClick()) {
			// Clear queued presses when not holding the K2 rifle.
		}
	}

	private static void sendControl(ControlAction action) {
		ClientPlayNetworking.send(new ControlPayload(action.ordinal()));
	}
}
