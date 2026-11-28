package com.example.myfirstmod.feature.ollamanpc;

import com.example.myfirstmod.MyFirstMod;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerEntityEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.event.player.UseEntityCallback;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.permissions.PermissionSet;
import net.minecraft.server.players.NameAndId;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.monster.Monster;
import net.minecraft.world.entity.npc.villager.Villager;
import net.minecraft.world.item.component.SwingAnimation;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.UUID;

public final class OllamaNpcFeature {
	static final String NPC_NAME = "Ollama NPC";
	private static final int FOLLOW_INTERVAL_TICKS = 10;
	private static final double FOLLOW_DISTANCE_SQUARED = 25.0D;
	private static final int MAX_COMMANDS_PER_MESSAGE = 8;
	private static final int MAX_COMMAND_LENGTH = 512;
	private static final double ACTION_SEARCH_RADIUS = 12.0D;
	private static final double INTERACTION_DISTANCE_SQUARED = 9.0D;
	private static final int ACTION_TIMEOUT_TICKS = 1200;
	private static final Map<UUID, CompanionState> COMPANIONS = new HashMap<>();
	private static int serverTicks;

	private OllamaNpcFeature() {
	}

	public static void initialize() {
		PayloadTypeRegistry.serverboundPlay().register(ActionPayload.TYPE, ActionPayload.CODEC);
		PayloadTypeRegistry.serverboundPlay().register(CommandPayload.TYPE, CommandPayload.CODEC);
		ServerPlayNetworking.registerGlobalReceiver(ActionPayload.TYPE,
				(payload, context) -> context.server().execute(() -> startAction(context.player(), payload)));
		ServerPlayNetworking.registerGlobalReceiver(CommandPayload.TYPE,
				(payload, context) -> context.server().execute(() -> executeCommands(context.player(), payload)));
		ServerEntityEvents.ENTITY_LOAD.register((entity, world) -> {
			if (entity instanceof Villager villager && isNpc(villager)) {
				protectNpc(villager);
			}
		});
		UseEntityCallback.EVENT.register((player, level, hand, entity, hitResult) -> {
			if (level.isClientSide() || !isNpc(entity)) {
				return InteractionResult.PASS;
			}
			if (!(player instanceof ServerPlayer owner) || !(entity instanceof Villager villager)) {
				return InteractionResult.SUCCESS;
			}
			protectNpc(villager);
			CompanionState current = COMPANIONS.get(villager.getUUID());
			if (current != null && !current.ownerId.equals(owner.getUUID())) {
				owner.sendSystemMessage(Component.literal("This Ollama NPC already belongs to another player."));
				return InteractionResult.SUCCESS;
			}
			if (current == null) {
				COMPANIONS.put(villager.getUUID(), new CompanionState(owner.getUUID(), villager));
				owner.sendSystemMessage(Component.literal(
						"Ollama NPC selected. Type a request in chat; Shift-right-click to deselect."));
			}
			return InteractionResult.SUCCESS;
		});
		ServerTickEvents.END_SERVER_TICK.register(OllamaNpcFeature::tick);
		ServerLifecycleEvents.SERVER_STOPPED.register(server -> {
			COMPANIONS.clear();
			serverTicks = 0;
		});
	}

	static boolean isNpc(Entity entity) {
		return entity.hasCustomName() && NPC_NAME.equals(entity.getCustomName().getString());
	}

	static String commandSelector(UUID npcId) {
		return "@e[tag=ollama_npc_" + npcId.toString().replace("-", "") + ",limit=1]";
	}

	private static void protectNpc(Villager villager) {
		villager.setPermanentlyInvulnerable(true);
		equipIfMissing(villager, EquipmentSlot.HEAD, Items.NETHERITE_HELMET);
		equipIfMissing(villager, EquipmentSlot.CHEST, Items.NETHERITE_CHESTPLATE);
		equipIfMissing(villager, EquipmentSlot.LEGS, Items.NETHERITE_LEGGINGS);
		equipIfMissing(villager, EquipmentSlot.FEET, Items.NETHERITE_BOOTS);
		villager.addTag("ollama_npc_" + villager.getUUID().toString().replace("-", ""));
	}

	private static void equipIfMissing(Villager villager, EquipmentSlot slot, Item item) {
		if (!villager.getItemBySlot(slot).is(item)) {
			villager.setItemSlot(slot, new ItemStack(item));
		}
	}

	private static void startAction(ServerPlayer owner, ActionPayload payload) {
		UUID npcId;
		try {
			npcId = UUID.fromString(payload.npcId());
		} catch (IllegalArgumentException exception) {
			return;
		}

		CompanionState state = COMPANIONS.get(npcId);
		Villager villager = state == null ? null : state.villager;
		if (villager == null || !owner.getUUID().equals(state.ownerId) || !villager.isAlive()) {
			owner.sendSystemMessage(Component.literal(
					"Ollama NPC is not registered to you. Right-click the companion and try again."));
			return;
		}
		if (owner.level().getServer() == null) {
			return;
		}
		if (!(owner.level() instanceof ServerLevel level)) {
			return;
		}

		String action = payload.action().toLowerCase(java.util.Locale.ROOT);
		String target = payload.target().strip().toLowerCase(java.util.Locale.ROOT);
		if (target.length() > 64 || target.isBlank()) {
			owner.sendSystemMessage(Component.literal("Ollama NPC received an invalid action target."));
			return;
		}
		if (action.equals("attack")) {
			Monster monster = findMonster(villager, target);
			if (monster == null) {
				owner.sendSystemMessage(Component.literal("No matching hostile mob is nearby."));
				return;
			}
			clearMiningAnimation(state, villager);
			state.action = CompanionAction.ATTACK;
			state.targetEntityId = monster.getUUID();
			state.actionTicks = 0;
			state.attackCooldown = 0;
			state.miningPosition = null;
			owner.sendSystemMessage(Component.literal("Ollama NPC is moving to attack " + monster.getName().getString() + "."));
			return;
		}
		if (action.equals("mine")) {
			BlockPos block = findMineTarget(level, villager, target);
			if (block == null) {
				owner.sendSystemMessage(Component.literal("No matching breakable block is nearby."));
				return;
			}
			clearMiningAnimation(state, villager);
			state.action = CompanionAction.MINE;
			state.miningPosition = block;
			state.miningProgress = 0.0F;
			state.actionTicks = 0;
			owner.sendSystemMessage(Component.literal("Ollama NPC is moving to mine a nearby block."));
			return;
		}
		owner.sendSystemMessage(Component.literal("Ollama NPC received an unsupported physical action."));
	}

	private static Monster findMonster(Villager villager, String target) {
		return villager.level().getEntitiesOfClass(Monster.class,
						villager.getBoundingBox().inflate(ACTION_SEARCH_RADIUS),
						monster -> monster.isAlive() && matchesTarget(
								BuiltInRegistries.ENTITY_TYPE.getKey(monster.getType()).getPath(), target))
				.stream()
				.min(java.util.Comparator.comparingDouble(villager::distanceToSqr))
				.orElse(null);
	}

	private static BlockPos findMineTarget(ServerLevel level, Villager villager, String target) {
		BlockPos center = villager.blockPosition();
		BlockPos closest = null;
		double closestDistance = Double.MAX_VALUE;
		for (BlockPos candidate : BlockPos.betweenClosed(
				center.offset(-6, -3, -6), center.offset(6, 3, 6))) {
			BlockPos position = candidate.immutable();
			BlockState block = level.getBlockState(position);
			float hardness = block.getDestroySpeed(level, position);
			String blockId = BuiltInRegistries.BLOCK.getKey(block.getBlock()).getPath();
			if (position.getY() < center.getY()
					|| villager.distanceToSqr(Vec3.atCenterOf(position)) < 2.25D
					|| block.isAir() || block.hasBlockEntity() || hardness < 0.0F || hardness > 10.0F
					|| !matchesTarget(blockId, target)) {
				continue;
			}
			double distance = villager.distanceToSqr(Vec3.atCenterOf(position));
			if (distance < closestDistance) {
				closest = position;
				closestDistance = distance;
			}
		}
		return closest;
	}

	private static boolean matchesTarget(String id, String target) {
		String normalizedTarget = target.replace(" ", "_");
		return normalizedTarget.equals("any")
				|| normalizedTarget.equals("nearest")
				|| normalizedTarget.equals("nearby")
				|| normalizedTarget.equals("block")
				|| normalizedTarget.equals("blocks")
				|| normalizedTarget.equals("hostile")
				|| normalizedTarget.equals("hostile_mob")
				|| normalizedTarget.equals("hostile_mobs")
				|| id.contains(normalizedTarget);
	}

	private static void clearMiningAnimation(CompanionState state, Villager villager) {
		if (state.miningPosition != null && villager.level() instanceof ServerLevel level) {
			level.destroyBlockProgress(villager.getId(), state.miningPosition, -1);
		}
		villager.getNavigation().stop();
	}

	private static void executeCommands(ServerPlayer owner, CommandPayload payload) {
		UUID npcId;
		try {
			npcId = UUID.fromString(payload.npcId());
		} catch (IllegalArgumentException exception) {
			return;
		}

		CompanionState state = COMPANIONS.get(npcId);
		Villager villager = state == null ? null : state.villager;
		MinecraftServer server = owner.level().getServer();
		if (server == null
				|| !server.isSingleplayer()
				|| !server.isSingleplayerOwner(new NameAndId(owner.getGameProfile()))) {
			owner.sendSystemMessage(Component.literal(
					"Ollama NPC commands are only enabled for its owner in a local singleplayer world."));
			return;
		}
		if (villager == null || !owner.getUUID().equals(state.ownerId) || !villager.isAlive()) {
			owner.sendSystemMessage(Component.literal(
					"Ollama NPC is not registered to you. Right-click the companion and try again."));
			return;
		}

		String[] commands = payload.commands().split("\\R", -1);
		if (commands.length == 0 || commands.length > MAX_COMMANDS_PER_MESSAGE) {
			owner.sendSystemMessage(Component.literal("Ollama returned too many game commands."));
			return;
		}
		List<String> validatedCommands = new ArrayList<>();
		for (String rawCommand : commands) {
			String command = rawCommand.strip();
			if (command.isEmpty()) {
				continue;
			}
			if (command.length() > MAX_COMMAND_LENGTH
					|| command.startsWith("//")) {
				owner.sendSystemMessage(Component.literal("Ollama returned an invalid game command."));
				return;
			}
			if (command.startsWith("/")) {
				command = command.substring(1);
			}
			if (command.isEmpty()) {
				owner.sendSystemMessage(Component.literal("Ollama returned an invalid game command."));
				return;
			}
			validatedCommands.add(command);
		}
		var source = server.createCommandSourceStack()
				.withEntity(owner)
				.withLevel(owner.level())
				.withPosition(owner.position())
				.withRotation(owner.getRotationVector())
				.withPermission(PermissionSet.ALL_PERMISSIONS);

		int executed = 0;
		for (String command : validatedCommands) {
			try {
				server.getCommands().performPrefixedCommand(source, command);
				executed++;
			} catch (RuntimeException exception) {
				MyFirstMod.LOGGER.warn("Could not execute Ollama NPC game command: {}", command, exception);
				owner.sendSystemMessage(Component.literal(
						"Ollama NPC could not execute a generated game command. See the game log for details."));
				return;
			}
		}
		if (executed > 0) {
			owner.sendSystemMessage(Component.literal("Sent " + executed + " game command(s) to Minecraft."));
		}
	}

	private static void tick(MinecraftServer server) {
		serverTicks++;
		Iterator<Map.Entry<UUID, CompanionState>> iterator = COMPANIONS.entrySet().iterator();
		while (iterator.hasNext()) {
			CompanionState state = iterator.next().getValue();
			Villager villager = state.villager;
			if (!villager.isAlive() || villager.isRemoved() || !isNpc(villager)) {
				iterator.remove();
				continue;
			}
			protectNpc(villager);
			ServerPlayer owner = server.getPlayerList().getPlayer(state.ownerId);
			if (owner == null || !owner.level().equals(villager.level())) {
				villager.getNavigation().stop();
				continue;
			}
			if (state.action != CompanionAction.NONE) {
				tickAction(state, villager, owner);
				continue;
			}
			if (serverTicks % FOLLOW_INTERVAL_TICKS != 0) {
				continue;
			}
			if (villager.distanceToSqr(owner) > FOLLOW_DISTANCE_SQUARED) {
				villager.getNavigation().moveTo(owner, 1.0D);
			} else {
				villager.getNavigation().stop();
			}
		}
	}

	private static void tickAction(CompanionState state, Villager villager, ServerPlayer owner) {
		if (!(villager.level() instanceof ServerLevel level) || ++state.actionTicks > ACTION_TIMEOUT_TICKS) {
			finishAction(state, owner, "The task timed out.");
			return;
		}
		if (state.action == CompanionAction.ATTACK) {
			Entity target = level.getEntity(state.targetEntityId);
			if (!(target instanceof Monster monster) || !monster.isAlive()) {
				finishAction(state, owner, "The target is no longer available.");
				return;
			}
			if (villager.distanceToSqr(monster) > INTERACTION_DISTANCE_SQUARED) {
				villager.getNavigation().moveTo(monster, 1.15D);
				return;
			}
			villager.getNavigation().stop();
			if (--state.attackCooldown <= 0) {
				villager.swing(InteractionHand.MAIN_HAND, SwingAnimation.DEFAULT);
				monster.hurt(level.damageSources().mobAttack(villager), 4.0F);
				state.attackCooldown = 20;
				if (!monster.isAlive()) {
					finishAction(state, owner, "Target defeated.");
				}
			}
			return;
		}
		if (state.action != CompanionAction.MINE || state.miningPosition == null) {
			finishAction(state, owner, "The task could not be completed.");
			return;
		}
		BlockPos position = state.miningPosition;
		BlockState block = level.getBlockState(position);
		float hardness = block.getDestroySpeed(level, position);
		if (block.isAir() || block.hasBlockEntity() || hardness < 0.0F || hardness > 10.0F) {
			level.destroyBlockProgress(villager.getId(), position, -1);
			finishAction(state, owner, "The block can no longer be mined.");
			return;
		}
		if (villager.distanceToSqr(Vec3.atCenterOf(position)) > INTERACTION_DISTANCE_SQUARED) {
			villager.getNavigation().moveTo(position.getX() + 0.5D, position.getY(), position.getZ() + 0.5D, 1.0D);
			return;
		}
		villager.getNavigation().stop();
		villager.swing(InteractionHand.MAIN_HAND, SwingAnimation.DEFAULT);
		state.miningProgress = hardness == 0.0F
				? 1.0F
				: state.miningProgress + 1.0F / (hardness * 30.0F);
		int stage = Math.min(9, (int) (state.miningProgress * 10.0F));
		level.destroyBlockProgress(villager.getId(), position, stage);
		if (state.miningProgress >= 1.0F) {
			level.destroyBlockProgress(villager.getId(), position, -1);
			level.destroyBlock(position, true, villager, 1);
			finishAction(state, owner, "Block mined.");
		}
	}

	private static void finishAction(CompanionState state, ServerPlayer owner, String message) {
		state.action = CompanionAction.NONE;
		state.targetEntityId = null;
		state.miningPosition = null;
		state.miningProgress = 0.0F;
		state.actionTicks = 0;
		if (owner.isAlive()) {
			owner.sendSystemMessage(Component.literal("[Ollama NPC] " + message));
		}
	}

	private enum CompanionAction {
		NONE,
		ATTACK,
		MINE
	}

	public record ActionPayload(String npcId, String action, String target) implements CustomPacketPayload {
		public static final Type<ActionPayload> TYPE = new Type<>(MyFirstMod.id("companion_action"));
		public static final StreamCodec<RegistryFriendlyByteBuf, ActionPayload> CODEC = StreamCodec.composite(
				ByteBufCodecs.stringUtf8(36), ActionPayload::npcId,
				ByteBufCodecs.stringUtf8(16), ActionPayload::action,
				ByteBufCodecs.stringUtf8(64), ActionPayload::target,
				ActionPayload::new);

		@Override
		public Type<ActionPayload> type() {
			return TYPE;
		}
	}

	private static final class CompanionState {
		private final UUID ownerId;
		private final Villager villager;
		private CompanionAction action = CompanionAction.NONE;
		private UUID targetEntityId;
		private BlockPos miningPosition;
		private float miningProgress;
		private int actionTicks;
		private int attackCooldown;

		private CompanionState(UUID ownerId, Villager villager) {
			this.ownerId = ownerId;
			this.villager = villager;
		}
	}

	public record CommandPayload(String npcId, String commands) implements CustomPacketPayload {
		public static final Type<CommandPayload> TYPE = new Type<>(MyFirstMod.id("companion_commands"));
		public static final StreamCodec<RegistryFriendlyByteBuf, CommandPayload> CODEC = StreamCodec.composite(
				ByteBufCodecs.stringUtf8(36), CommandPayload::npcId,
				ByteBufCodecs.stringUtf8(4096), CommandPayload::commands,
				CommandPayload::new);

		@Override
		public Type<CommandPayload> type() {
			return TYPE;
		}
	}
}
