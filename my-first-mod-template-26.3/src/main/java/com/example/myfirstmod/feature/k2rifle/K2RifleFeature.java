package com.example.myfirstmod.feature.k2rifle;

import com.example.myfirstmod.MyFirstMod;
import com.example.myfirstmod.feature.k2rifle.K2RifleItem.FireMode;
import net.fabricmc.fabric.api.creativetab.v1.CreativeModeTabEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.core.Registry;
import net.minecraft.core.particles.BlockParticleOption;
import net.minecraft.core.particles.DustParticleOptions;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.projectile.ProjectileUtil;
import net.minecraft.world.item.CreativeModeTabs;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.EntityHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

public final class K2RifleFeature {
	public static final Identifier K2_RIFLE_ID = MyFirstMod.id("k2_rifle");
	public static final ResourceKey<Item> K2_RIFLE_KEY = ResourceKey.create(Registries.ITEM, K2_RIFLE_ID);
	public static final K2RifleItem K2_RIFLE = Registry.register(
			BuiltInRegistries.ITEM,
			K2_RIFLE_KEY,
			new K2RifleItem(new Item.Properties().setId(K2_RIFLE_KEY).stacksTo(1)));

	private static final double RANGE_DISTANCE = 128.0D;
	private static final float BASE_DAMAGE = 8.0F;
	private static final float HEADSHOT_MULTIPLIER = 1.5F;
	private static final double HEADSHOT_HEIGHT_RATIO = 0.72D;
	private static final double SNEAK_SPREAD = 0.004D;
	private static final double STAND_SPREAD = 0.012D;
	private static final double MOVE_SPREAD = 0.032D;
	private static final double TRACER_STEP_DISTANCE = 3.5D;
	private static final int AUTO_FIRE_INTERVAL_TICKS = 2;
	private static final int SEMI_COOLDOWN_TICKS = 4;
	private static final int BURST_SHOT_COUNT = 3;
	private static final int BURST_INTERVAL_TICKS = 2;
	private static final int BURST_COOLDOWN_TICKS = 6;
	private static final int RELOAD_DURATION_TICKS = 36;
	private static final int HUD_REFRESH_INTERVAL_TICKS = 10;
	private static final int TRACER_COLOR = 0xFFE082;
	private static final int HIT_BLOOD_COLOR = 0xCC2222;
	private static final DustParticleOptions TRACER_PARTICLE = new DustParticleOptions(TRACER_COLOR, 0.55F);
	private static final DustParticleOptions HIT_PARTICLE = new DustParticleOptions(HIT_BLOOD_COLOR, 0.85F);

	private static final Map<UUID, RifleRuntimeState> PLAYER_STATES = new HashMap<>();
	private static boolean initialized;

	private K2RifleFeature() {
	}

	public static void initialize() {
		if (initialized) {
			return;
		}
		initialized = true;

		CreativeModeTabEvents.modifyOutputEvent(CreativeModeTabs.COMBAT)
				.register(output -> output.accept(K2_RIFLE));

		PayloadTypeRegistry.serverboundPlay().register(ControlPayload.TYPE, ControlPayload.CODEC);
		PayloadTypeRegistry.clientboundPlay().register(RecoilPayload.TYPE, RecoilPayload.CODEC);

		ServerPlayNetworking.registerGlobalReceiver(ControlPayload.TYPE,
				(payload, context) -> context.server().execute(() -> handleControl(context.player(), payload)));
		ServerTickEvents.END_SERVER_TICK.register(K2RifleFeature::tickPlayers);
		ServerLifecycleEvents.SERVER_STOPPED.register(server -> PLAYER_STATES.clear());
	}

	private static void handleControl(ServerPlayer player, ControlPayload payload) {
		if (!player.isAlive() || player.isSpectator()) {
			return;
		}
		ItemStack mainHand = player.getMainHandItem();
		if (!mainHand.is(K2_RIFLE)) {
			return;
		}

		ControlAction action = ControlAction.fromOrdinal(payload.actionOrdinal());
		if (action == null) {
			return;
		}

		RifleRuntimeState state = PLAYER_STATES.computeIfAbsent(player.getUUID(), ignored -> new RifleRuntimeState());
		switch (action) {
			case TRIGGER_PRESS -> handleTrigger(player, mainHand, state, true);
			case TRIGGER_HOLD -> handleTrigger(player, mainHand, state, false);
			case RELOAD -> startReload(player, mainHand, state);
			case CYCLE_MODE -> cycleFireMode(player, mainHand, state);
		}
	}

	private static void handleTrigger(ServerPlayer player, ItemStack stack, RifleRuntimeState state, boolean freshPress) {
		if (state.reloadTicksRemaining > 0 || state.fireCooldownTicks > 0 || state.burstShotsRemaining > 0) {
			return;
		}

		int ammo = K2RifleItem.getAmmo(stack);
		if (ammo <= 0) {
			if (freshPress) {
				player.level().playSound(null, player.getX(), player.getY(), player.getZ(),
						SoundEvents.DISPENSER_FAIL, SoundSource.PLAYERS, 0.8F, 1.4F);
				startReload(player, stack, state);
			}
			return;
		}

		FireMode mode = K2RifleItem.getFireMode(stack);
		if (mode == FireMode.SEMI) {
			if (!freshPress) {
				return;
			}
			fireSingleRound(player, stack);
			state.fireCooldownTicks = SEMI_COOLDOWN_TICKS;
			return;
		}

		if (mode == FireMode.BURST) {
			if (!freshPress) {
				return;
			}
			if (fireSingleRound(player, stack)) {
				int remaining = Math.min(BURST_SHOT_COUNT - 1, K2RifleItem.getAmmo(stack));
				state.burstShotsRemaining = remaining;
				state.burstDelayTicks = BURST_INTERVAL_TICKS;
				if (remaining == 0) {
					state.fireCooldownTicks = BURST_COOLDOWN_TICKS;
				}
			}
			return;
		}

		fireSingleRound(player, stack);
		state.fireCooldownTicks = AUTO_FIRE_INTERVAL_TICKS;
	}

	private static void startReload(ServerPlayer player, ItemStack stack, RifleRuntimeState state) {
		if (state.reloadTicksRemaining > 0) {
			return;
		}
		if (K2RifleItem.getAmmo(stack) >= K2RifleItem.MAX_AMMO) {
			sendStatusOverlay(player, stack, state);
			return;
		}

		state.burstShotsRemaining = 0;
		state.burstDelayTicks = 0;
		state.reloadTicksRemaining = RELOAD_DURATION_TICKS;
		state.reloadingSlot = player.getInventory().getSelectedSlot();
		player.level().playSound(null, player.getX(), player.getY(), player.getZ(),
				SoundEvents.IRON_TRAPDOOR_OPEN, SoundSource.PLAYERS, 0.7F, 1.5F);
		player.sendOverlayMessage(Component.literal("[K2] 재장전 중..."));
	}

	private static void cycleFireMode(ServerPlayer player, ItemStack stack, RifleRuntimeState state) {
		FireMode nextMode = K2RifleItem.getFireMode(stack).next();
		K2RifleItem.setFireMode(stack, nextMode);
		state.burstShotsRemaining = 0;
		state.burstDelayTicks = 0;
		player.level().playSound(null, player.getX(), player.getY(), player.getZ(),
				SoundEvents.COMPARATOR_CLICK, SoundSource.PLAYERS, 0.8F, 1.6F);
		sendStatusOverlay(player, stack, state);
	}

	private static void tickPlayers(MinecraftServer server) {
		Set<UUID> onlinePlayers = new HashSet<>();
		for (ServerPlayer player : server.getPlayerList().getPlayers()) {
			UUID playerId = player.getUUID();
			onlinePlayers.add(playerId);

			RifleRuntimeState state = PLAYER_STATES.get(playerId);
			ItemStack mainHand = player.getMainHandItem();
			boolean holdingRifle = player.isAlive() && mainHand.is(K2_RIFLE);

			if (state == null) {
				if (holdingRifle) {
					RifleRuntimeState created = new RifleRuntimeState();
					PLAYER_STATES.put(playerId, created);
					sendStatusOverlay(player, mainHand, created);
				}
				continue;
			}

			if (state.fireCooldownTicks > 0) {
				state.fireCooldownTicks--;
			}

			if (state.reloadTicksRemaining > 0) {
				if (!holdingRifle || player.getInventory().getSelectedSlot() != state.reloadingSlot) {
					state.reloadTicksRemaining = 0;
					state.reloadingSlot = -1;
				} else {
					state.reloadTicksRemaining--;
					if (state.reloadTicksRemaining == 0) {
						K2RifleItem.setAmmo(mainHand, K2RifleItem.MAX_AMMO);
						state.reloadingSlot = -1;
						player.level().playSound(null, player.getX(), player.getY(), player.getZ(),
								SoundEvents.CROSSBOW_LOADING_END.value(), SoundSource.PLAYERS, 0.9F, 1.35F);
						sendStatusOverlay(player, mainHand, state);
					}
				}
			} else if (state.burstShotsRemaining > 0) {
				if (!holdingRifle) {
					state.burstShotsRemaining = 0;
					state.burstDelayTicks = 0;
				} else if (state.burstDelayTicks > 0) {
					state.burstDelayTicks--;
				} else {
					if (fireSingleRound(player, mainHand) && state.burstShotsRemaining > 1
							&& K2RifleItem.getAmmo(mainHand) > 0) {
						state.burstShotsRemaining--;
						state.burstDelayTicks = BURST_INTERVAL_TICKS;
					} else {
						state.burstShotsRemaining = 0;
						state.burstDelayTicks = 0;
						state.fireCooldownTicks = BURST_COOLDOWN_TICKS;
					}
				}
			}

			if (holdingRifle && state.reloadTicksRemaining == 0) {
				state.hudTicks++;
				if (state.hudTicks >= HUD_REFRESH_INTERVAL_TICKS) {
					state.hudTicks = 0;
					sendStatusOverlay(player, mainHand, state);
				}
			} else {
				state.hudTicks = 0;
			}
		}

		PLAYER_STATES.keySet().retainAll(onlinePlayers);
	}

	private static boolean fireSingleRound(ServerPlayer player, ItemStack stack) {
		int ammo = K2RifleItem.getAmmo(stack);
		if (ammo <= 0) {
			return false;
		}

		K2RifleItem.setAmmo(stack, ammo - 1);
		ServerLevel level = player.level();
		Vec3 eyePos = player.getEyePosition();
		Vec3 aimDir = computeSpreadDirection(player, level);
		Vec3 maxEnd = eyePos.add(aimDir.scale(RANGE_DISTANCE));

		BlockHitResult blockHit = level.clip(new ClipContext(
				eyePos, maxEnd, ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, player));
		double maxEntityDist = blockHit.getType() != HitResult.Type.MISS
				? blockHit.getLocation().distanceTo(eyePos)
				: RANGE_DISTANCE;
		Vec3 clampedEnd = eyePos.add(aimDir.scale(maxEntityDist));

		AABB searchBox = player.getBoundingBox().expandTowards(aimDir.scale(maxEntityDist)).inflate(1.0D);
		EntityHitResult entityHit = ProjectileUtil.getEntityHitResult(
				level,
				player,
				eyePos,
				clampedEnd,
				searchBox,
				entity -> !entity.isSpectator() && entity.isPickable() && entity != player && entity.isAlive(),
				0.2F);

		Vec3 impactPos = clampedEnd;
		if (entityHit != null) {
			impactPos = entityHit.getLocation();
			applyBulletHit(player, level, entityHit.getEntity(), impactPos);
		} else if (blockHit.getType() == HitResult.Type.BLOCK) {
			impactPos = blockHit.getLocation();
			spawnBlockImpact(level, blockHit);
		}

		spawnMuzzleAndTracer(player, level, eyePos, aimDir, impactPos);
		playGunshotSound(player, level);
		sendRecoilPacket(player);
		sendStatusOverlay(player, stack, null);

		if (ammo - 1 == 0) {
			level.playSound(null, player.getX(), player.getY(), player.getZ(),
					SoundEvents.DISPENSER_FAIL, SoundSource.PLAYERS, 0.7F, 1.6F);
		}
		return true;
	}

	private static Vec3 computeSpreadDirection(ServerPlayer player, ServerLevel level) {
		Vec3 look = player.getViewVector(1.0F);
		double spread = STAND_SPREAD;
		if (player.isShiftKeyDown() && player.onGround()) {
			spread = SNEAK_SPREAD;
		} else if (!player.onGround() || player.isSprinting() || player.getDeltaMovement().horizontalDistanceSqr() > 0.002D) {
			spread = MOVE_SPREAD;
		}

		double rx = level.getRandom().nextGaussian() * spread;
		double ry = level.getRandom().nextGaussian() * spread;
		double rz = level.getRandom().nextGaussian() * spread;
		return look.add(rx, ry, rz).normalize();
	}

	private static void applyBulletHit(ServerPlayer attacker, ServerLevel level, Entity target, Vec3 hitPos) {
		boolean headshot = false;
		float damage = BASE_DAMAGE;
		if (target instanceof LivingEntity living) {
			double headshotThreshold = living.getY() + living.getBbHeight() * HEADSHOT_HEIGHT_RATIO;
			headshot = hitPos.y >= headshotThreshold;
			if (headshot) {
				damage = BASE_DAMAGE * HEADSHOT_MULTIPLIER;
			}
			living.setInvulnerableTime(0);
		}

		target.hurt(level.damageSources().playerAttack(attacker), damage);
		level.sendParticles(headshot ? ParticleTypes.CRIT : HIT_PARTICLE,
				hitPos.x, hitPos.y, hitPos.z,
				headshot ? 10 : 6, 0.12D, 0.12D, 0.12D, 0.06D);
		attacker.playSound(
				headshot ? SoundEvents.EXPERIENCE_ORB_PICKUP : SoundEvents.ARROW_HIT_PLAYER,
				0.55F,
				headshot ? 1.85F : 1.35F);
	}

	private static void spawnBlockImpact(ServerLevel level, BlockHitResult blockHit) {
		BlockState hitState = level.getBlockState(blockHit.getBlockPos());
		Vec3 pos = blockHit.getLocation();
		if (!hitState.isAir()) {
			level.sendParticles(new BlockParticleOption(ParticleTypes.BLOCK, hitState),
					pos.x, pos.y, pos.z, 6, 0.08D, 0.08D, 0.08D, 0.08D);
		}
		level.sendParticles(ParticleTypes.SMOKE, pos.x, pos.y, pos.z, 2, 0.04D, 0.04D, 0.04D, 0.02D);
	}

	private static void spawnMuzzleAndTracer(
			ServerPlayer player,
			ServerLevel level,
			Vec3 eyePos,
			Vec3 aimDir,
			Vec3 impactPos) {
		Vec3 right = aimDir.cross(new Vec3(0.0D, 1.0D, 0.0D));
		if (right.lengthSqr() < 1.0E-5D) {
			right = new Vec3(1.0D, 0.0D, 0.0D);
		} else {
			right = right.normalize();
		}
		Vec3 muzzle = eyePos.add(aimDir.scale(0.85D)).add(right.scale(0.2D)).add(0.0D, -0.1D, 0.0D);

		level.sendParticles(ParticleTypes.SMALL_FLAME, muzzle.x, muzzle.y, muzzle.z,
				2, 0.02D, 0.02D, 0.02D, 0.01D);
		level.sendParticles(ParticleTypes.SMOKE, muzzle.x, muzzle.y, muzzle.z,
				1, 0.03D, 0.03D, 0.03D, 0.01D);

		double totalDist = muzzle.distanceTo(impactPos);
		Vec3 rayDir = impactPos.subtract(muzzle).normalize();
		for (double d = TRACER_STEP_DISTANCE; d < totalDist; d += TRACER_STEP_DISTANCE) {
			Vec3 point = muzzle.add(rayDir.scale(d));
			level.sendParticles(TRACER_PARTICLE, point.x, point.y, point.z, 1, 0.0D, 0.0D, 0.0D, 0.0D);
		}
	}

	private static void playGunshotSound(ServerPlayer player, ServerLevel level) {
		float pitchJitter = (level.getRandom().nextFloat() - 0.5F) * 0.14F;
		level.playSound(null, player.getX(), player.getY(), player.getZ(),
				SoundEvents.FIREWORK_ROCKET_BLAST, SoundSource.PLAYERS, 1.35F, 1.35F + pitchJitter);
		level.playSound(null, player.getX(), player.getY(), player.getZ(),
				SoundEvents.GENERIC_EXPLODE.value(), SoundSource.PLAYERS, 0.3F, 1.85F + pitchJitter);
	}

	private static void sendRecoilPacket(ServerPlayer player) {
		float scale = player.isShiftKeyDown() ? 0.55F : 1.0F;
		float pitchKick = -(1.15F + player.level().getRandom().nextFloat() * 0.45F) * scale;
		float yawKick = (player.level().getRandom().nextFloat() - 0.5F) * 0.8F * scale;
		ServerPlayNetworking.send(player, new RecoilPayload(pitchKick, yawKick));
	}

	private static void sendStatusOverlay(ServerPlayer player, ItemStack stack, RifleRuntimeState state) {
		if (state != null && state.reloadTicksRemaining > 0) {
			return;
		}
		int ammo = K2RifleItem.getAmmo(stack);
		FireMode mode = K2RifleItem.getFireMode(stack);
		String ammoHint = ammo == 0 ? " [R 재장전]" : "";
		player.sendOverlayMessage(Component.literal(
				"[K2] " + mode.displayName() + " | 탄약: " + ammo + " / " + K2RifleItem.MAX_AMMO + ammoHint));
	}

	public enum ControlAction {
		TRIGGER_PRESS,
		TRIGGER_HOLD,
		RELOAD,
		CYCLE_MODE;

		public static ControlAction fromOrdinal(int ordinal) {
			ControlAction[] values = values();
			if (ordinal < 0 || ordinal >= values.length) {
				return null;
			}
			return values[ordinal];
		}
	}

	public record ControlPayload(int actionOrdinal) implements CustomPacketPayload {
		public static final Type<ControlPayload> TYPE = new Type<>(MyFirstMod.id("k2_control"));
		public static final StreamCodec<RegistryFriendlyByteBuf, ControlPayload> CODEC = StreamCodec.composite(
				ByteBufCodecs.VAR_INT, ControlPayload::actionOrdinal,
				ControlPayload::new);

		@Override
		public Type<? extends CustomPacketPayload> type() {
			return TYPE;
		}
	}

	public record RecoilPayload(float pitchKick, float yawKick) implements CustomPacketPayload {
		public static final Type<RecoilPayload> TYPE = new Type<>(MyFirstMod.id("k2_recoil"));
		public static final StreamCodec<RegistryFriendlyByteBuf, RecoilPayload> CODEC = StreamCodec.composite(
				ByteBufCodecs.FLOAT, RecoilPayload::pitchKick,
				ByteBufCodecs.FLOAT, RecoilPayload::yawKick,
				RecoilPayload::new);

		@Override
		public Type<? extends CustomPacketPayload> type() {
			return TYPE;
		}
	}

	private static final class RifleRuntimeState {
		private int fireCooldownTicks;
		private int burstShotsRemaining;
		private int burstDelayTicks;
		private int reloadTicksRemaining;
		private int reloadingSlot = -1;
		private int hudTicks;
	}
}
