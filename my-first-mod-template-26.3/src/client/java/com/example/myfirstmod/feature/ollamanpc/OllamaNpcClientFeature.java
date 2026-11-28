package com.example.myfirstmod.feature.ollamanpc;

import com.example.myfirstmod.MyFirstMod;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.fabricmc.fabric.api.client.message.v1.ClientSendMessageEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.fabric.api.event.player.UseEntityCallback;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.npc.villager.Villager;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

public final class OllamaNpcClientFeature {
	private static final String OLLAMA_URL =
			System.getProperty("my-first-mod.ollama.url", "http://localhost:11434").replaceAll("/+$", "");
	private static final String MODEL =
			System.getProperty("my-first-mod.ollama.model", "gemma4:e4b-mlx");
	private static final String SYSTEM_PROMPT = """
			당신은 마인크래프트 싱글플레이 세계에서 플레이어를 돕는 동료 주민입니다.
			일반 채팅에 적힌 자연어 요청을 이해하고 가능한 경우 주민이 직접 수행할 행동을 선택하세요.
			반드시 아래 JSON 형식만 반환하세요:
			{"reply":"플레이어에게 보여줄 간결한 한국어 답변","action":"none|attack|mine|command","target":"target id or any","commands":["minecraft command"]}
			공격 요청은 action을 attack으로, target은 좀비라면 zombie처럼 마인크래프트 엔티티 ID의 영어 path로 설정하세요. 불특정 몹은 any를 사용합니다.
			블록을 부수라는 요청은 action을 mine으로 설정하세요. 특정 블록은 stone, oak_log 같은 영어 마인크래프트 블록 ID path로, 아무 블록은 any로 요청합니다.
			attack과 mine은 NPC가 실제로 이동하고 공격/채굴 애니메이션을 수행하는 행동입니다. 이 경우 commands는 반드시 빈 배열이어야 합니다.
			기타 복합 요청 중 직접 행동으로 지원되지 않는 것은 action을 command로 설정하고 Minecraft 명령을 최대 8개까지 commands에 넣으세요. 대화만 필요한 메시지는 action을 none, target을 빈 문자열로, commands를 빈 배열로 둡니다.
			서버는 마인크래프트의 명령 디스패처에 명령을 전달합니다. @s는 명령을 요청한 플레이어입니다.
			동료는 아래 tag로 지정할 수 있습니다. 예: tp <npc selector> @s, execute as <npc selector> at @s run ...
			아이템 지급은 give @s minecraft:oak_boat 1처럼 할 수 있습니다. 블록, 아이템, 엔티티의 유효한 마인크래프트 ID를 사용하세요.
			현재 플레이어 위치를 기준으로 상대좌표(~)를 사용할 수 있습니다.
			일반 채팅이나 명령 응답은 다른 플레이어에게 보내지 않습니다.
			게임 내부의 명령만 생성하세요. 운영체제, 파일, 셸, 네트워크 요청을 시도하는 내용은 절대 만들지 마세요.
			명령이 실패하거나 바닐라 명령만으로 실제 행동을 재현할 수 없으면 성공했다고 주장하지 말고 그 한계를 reply에 설명하세요.
			""";
	private static final int MAX_HISTORY_MESSAGES = 12;
	private static final int MAX_COMMANDS_PER_MESSAGE = 8;
	private static final int MAX_COMMAND_LENGTH = 512;
	private static final HttpClient HTTP_CLIENT = HttpClient.newBuilder()
			.connectTimeout(Duration.ofSeconds(5))
			.build();
	private static final Map<UUID, List<ChatMessage>> CONVERSATIONS = new HashMap<>();
	private static final Set<UUID> PENDING_REQUESTS = new HashSet<>();
	private static UUID selectedNpcId;

	private OllamaNpcClientFeature() {
	}

	public static void initialize() {
		ClientSendMessageEvents.ALLOW_CHAT.register(message -> {
			if (selectedNpcId == null) {
				return true;
			}
			if (!message.isBlank()) {
				askCompanion(message);
			}
			return false;
		});
		UseEntityCallback.EVENT.register((player, level, hand, entity, hitResult) -> {
			if (!level.isClientSide()
					|| !(player instanceof net.minecraft.client.player.LocalPlayer)
					|| !(entity instanceof Villager)
					|| !OllamaNpcFeature.isNpc(entity)) {
				return InteractionResult.PASS;
			}

			UUID npcId = entity.getUUID();
			if (player.isShiftKeyDown()) {
				selectedNpcId = null;
				showMessage("Ollama NPC chat selection cleared. Your chat will be sent normally.");
			} else {
				selectedNpcId = npcId;
				showMessage("Ollama NPC selected. Type a task in chat; Shift-right-click it to stop routing chat.");
			}
			return InteractionResult.SUCCESS;
		});
	}

	private static void askCompanion(String prompt) {
		Minecraft minecraft = Minecraft.getInstance();
		UUID npcId = selectedNpcId;
		if (npcId == null || minecraft.player == null) {
			return;
		}
		if (PENDING_REQUESTS.contains(npcId)) {
			showMessage("[Ollama NPC] I am still thinking about your last message.");
			return;
		}
		if (!ClientPlayNetworking.canSend(OllamaNpcFeature.CommandPayload.TYPE)) {
			showMessage("[Ollama NPC] The server does not have companion task networking available.");
			return;
		}

		List<ChatMessage> history = CONVERSATIONS.computeIfAbsent(npcId, ignored -> new ArrayList<>());
		JsonArray messages = new JsonArray();
		messages.add(message("system", SYSTEM_PROMPT));
		messages.add(message("system", "Player name: " + minecraft.player.getName().getString()
				+ ". Companion UUID: " + npcId + ". Companion selector: "
				+ OllamaNpcFeature.commandSelector(npcId) + "."));
		for (ChatMessage previous : history) {
			messages.add(message(previous.role(), previous.content()));
		}
		messages.add(message("user", prompt));

		JsonObject requestBody = new JsonObject();
		requestBody.addProperty("model", MODEL);
		requestBody.add("messages", messages);
		requestBody.addProperty("format", "json");
		requestBody.addProperty("stream", false);

		HttpRequest request;
		try {
			request = HttpRequest.newBuilder(URI.create(OLLAMA_URL + "/api/chat"))
					.timeout(Duration.ofMinutes(2))
					.header("Content-Type", "application/json")
					.POST(HttpRequest.BodyPublishers.ofString(requestBody.toString()))
					.build();
		} catch (IllegalArgumentException exception) {
			showMessage("[Ollama NPC] Invalid Ollama URL: " + exception.getMessage());
			return;
		}

		PENDING_REQUESTS.add(npcId);
		showMessage("[Ollama NPC] Thinking...");
		HTTP_CLIENT.sendAsync(request, HttpResponse.BodyHandlers.ofString())
				.whenComplete((response, failure) -> minecraft.execute(() -> {
					PENDING_REQUESTS.remove(npcId);
					if (failure != null) {
						MyFirstMod.LOGGER.warn("Could not reach Ollama at {}", OLLAMA_URL, failure);
						showMessage("[Ollama NPC] Could not reach Ollama at " + OLLAMA_URL + ".");
						return;
					}
					if (response.statusCode() < 200 || response.statusCode() >= 300) {
						showMessage("[Ollama NPC] Ollama returned HTTP " + response.statusCode()
								+ ". Check that model '" + MODEL + "' is installed.");
						return;
					}

					try {
						JsonObject envelope = JsonParser.parseString(response.body()).getAsJsonObject();
						JsonObject result = JsonParser.parseString(
								envelope.getAsJsonObject("message").get("content").getAsString()).getAsJsonObject();
						String reply = result.get("reply").getAsString().strip();
						String action = result.get("action").getAsString().strip().toLowerCase(java.util.Locale.ROOT);
						String target = result.get("target").getAsString().strip();
						if (!List.of("none", "attack", "mine", "command").contains(action)
								|| target.length() > 64
								|| ((action.equals("attack") || action.equals("mine"))
								&& result.getAsJsonArray("commands") != null
								&& !result.getAsJsonArray("commands").isEmpty())) {
							throw new IllegalArgumentException("Invalid action response");
						}
						JsonArray commandArray = result.getAsJsonArray("commands");
						if (commandArray == null || commandArray.size() > MAX_COMMANDS_PER_MESSAGE) {
							throw new IllegalArgumentException("Invalid command count");
						}
						List<String> commands = new ArrayList<>();
						for (int index = 0; index < commandArray.size(); index++) {
							String command = commandArray.get(index).getAsString().strip();
							if (command.length() > MAX_COMMAND_LENGTH
									|| command.indexOf('\n') >= 0
									|| command.indexOf('\r') >= 0) {
								throw new IllegalArgumentException("Invalid command");
							}
							if (!command.isEmpty()) {
								commands.add(command);
							}
						}
						String commandLines = String.join("\n", commands);
						if (commandLines.getBytes(java.nio.charset.StandardCharsets.UTF_8).length > 4096) {
							throw new IllegalArgumentException("Command payload is too large");
						}

						saveConversation(history, prompt, reply);
						if (!reply.isEmpty()) {
							showMessage("[Ollama NPC] " + reply);
						}
						if (npcId.equals(selectedNpcId)
								&& (action.equals("attack") || action.equals("mine"))) {
							if (!ClientPlayNetworking.canSend(OllamaNpcFeature.ActionPayload.TYPE)) {
								showMessage("[Ollama NPC] The server does not support companion actions.");
								return;
							}
							ClientPlayNetworking.send(new OllamaNpcFeature.ActionPayload(
									npcId.toString(), action, target));
						} else if (action.equals("command") && !commands.isEmpty()
								&& npcId.equals(selectedNpcId)) {
							ClientPlayNetworking.send(new OllamaNpcFeature.CommandPayload(
									npcId.toString(), commandLines));
						}
					} catch (RuntimeException exception) {
						MyFirstMod.LOGGER.warn("Ollama returned an invalid companion instruction.", exception);
						showMessage("[Ollama NPC] I could not understand that response. Please try again.");
					}
				}));
	}

	private static JsonObject message(String role, String content) {
		JsonObject message = new JsonObject();
		message.addProperty("role", role);
		message.addProperty("content", content);
		return message;
	}

	private static void saveConversation(List<ChatMessage> history, String prompt, String reply) {
		history.add(new ChatMessage("user", prompt));
		history.add(new ChatMessage("assistant", reply));
		while (history.size() > MAX_HISTORY_MESSAGES) {
			history.removeFirst();
		}
	}

	private static void showMessage(String message) {
		Minecraft minecraft = Minecraft.getInstance();
		if (minecraft.player != null) {
			minecraft.player.sendSystemMessage(Component.literal(message));
		}
	}

	private record ChatMessage(String role, String content) {
	}
}
