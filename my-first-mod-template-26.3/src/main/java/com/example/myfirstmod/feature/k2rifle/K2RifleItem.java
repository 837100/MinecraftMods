package com.example.myfirstmod.feature.k2rifle;

import net.minecraft.ChatFormatting;
import net.minecraft.core.component.DataComponents;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.TooltipFlag;
import net.minecraft.world.item.component.CustomData;
import net.minecraft.world.item.component.TooltipDisplay;
import net.minecraft.world.item.context.UseOnContext;
import net.minecraft.world.level.Level;

import java.util.function.Consumer;

public class K2RifleItem extends Item {
	public static final int MAX_AMMO = 30;
	private static final String TAG_AMMO = "ammo";
	private static final String TAG_FIRE_MODE = "fire_mode";
	private static final int BAR_COLOR_HIGH = 0x44DD66;
	private static final int BAR_COLOR_MID = 0xEEBB33;
	private static final int BAR_COLOR_LOW = 0xEE4444;

	public K2RifleItem(Properties properties) {
		super(properties);
	}

	@Override
	public InteractionResult use(Level level, Player player, InteractionHand hand) {
		if (hand == InteractionHand.MAIN_HAND) {
			return InteractionResult.FAIL;
		}
		return InteractionResult.PASS;
	}

	@Override
	public InteractionResult useOn(UseOnContext context) {
		if (context.getHand() == InteractionHand.MAIN_HAND) {
			return InteractionResult.FAIL;
		}
		return InteractionResult.PASS;
	}

	@Override
	public boolean isBarVisible(ItemStack stack) {
		return true;
	}

	@Override
	public int getBarWidth(ItemStack stack) {
		return Math.round((float) getAmmo(stack) * MAX_BAR_WIDTH / MAX_AMMO);
	}

	@Override
	public int getBarColor(ItemStack stack) {
		float ratio = (float) getAmmo(stack) / MAX_AMMO;
		if (ratio > 0.5F) {
			return BAR_COLOR_HIGH;
		}
		if (ratio > 0.2F) {
			return BAR_COLOR_MID;
		}
		return BAR_COLOR_LOW;
	}

	@Override
	public void appendHoverText(
			ItemStack stack,
			TooltipContext context,
			TooltipDisplay tooltipDisplay,
			Consumer<Component> tooltipAdder,
			TooltipFlag flag) {
		FireMode mode = getFireMode(stack);
		int ammo = getAmmo(stack);
		tooltipAdder.accept(Component.literal("조정간: " + mode.displayName() + " | 탄창: " + ammo + " / " + MAX_AMMO)
				.withStyle(ChatFormatting.GOLD));
		tooltipAdder.accept(Component.literal("기본 피해: 8.0 (헤드샷 12.0)")
				.withStyle(ChatFormatting.GRAY));
		tooltipAdder.accept(Component.literal("우클릭: 사격 | Shift+우클릭 또는 V: 조정간 | R: 재장전")
				.withStyle(ChatFormatting.DARK_GRAY));
	}

	public static int getAmmo(ItemStack stack) {
		CustomData customData = stack.get(DataComponents.CUSTOM_DATA);
		if (customData == null || customData.isEmpty()) {
			return MAX_AMMO;
		}
		CompoundTag tag = customData.copyTag();
		if (!tag.contains(TAG_AMMO)) {
			return MAX_AMMO;
		}
		return Math.clamp(tag.getIntOr(TAG_AMMO, MAX_AMMO), 0, MAX_AMMO);
	}

	public static void setAmmo(ItemStack stack, int ammo) {
		int clamped = Math.clamp(ammo, 0, MAX_AMMO);
		CustomData.update(DataComponents.CUSTOM_DATA, stack, tag -> tag.putInt(TAG_AMMO, clamped));
	}

	public static FireMode getFireMode(ItemStack stack) {
		CustomData customData = stack.get(DataComponents.CUSTOM_DATA);
		if (customData == null || customData.isEmpty()) {
			return FireMode.AUTO;
		}
		CompoundTag tag = customData.copyTag();
		return FireMode.fromId(tag.getStringOr(TAG_FIRE_MODE, FireMode.AUTO.id()));
	}

	public static void setFireMode(ItemStack stack, FireMode mode) {
		CustomData.update(DataComponents.CUSTOM_DATA, stack, tag -> tag.putString(TAG_FIRE_MODE, mode.id()));
	}

	public enum FireMode {
		SEMI("semi", "단발"),
		BURST("burst", "3점사"),
		AUTO("auto", "연발");

		private final String id;
		private final String displayName;

		FireMode(String id, String displayName) {
			this.id = id;
			this.displayName = displayName;
		}

		public String id() {
			return id;
		}

		public String displayName() {
			return displayName;
		}

		public FireMode next() {
			return switch (this) {
				case SEMI -> BURST;
				case BURST -> AUTO;
				case AUTO -> SEMI;
			};
		}

		public static FireMode fromId(String id) {
			for (FireMode mode : values()) {
				if (mode.id.equals(id)) {
					return mode;
				}
			}
			return AUTO;
		}
	}
}
