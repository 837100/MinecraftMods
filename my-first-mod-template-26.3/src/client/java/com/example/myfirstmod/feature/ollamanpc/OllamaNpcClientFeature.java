package com.example.myfirstmod.feature.ollamanpc;

import com.example.myfirstmod.MyFirstMod;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.fabricmc.fabric.api.client.message.v1.ClientSendMessageEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.fabric.api.event.player.UseEntityCallback;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.npc.villager.Villager;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

public final class OllamaNpcClientFeature {
	private static final String DEFAULT_MODEL = "gemma4:e4b-mlx";
	private static final String OLLAMA_URL =
			System.getProperty("my-first-mod.ollama.url", "http://localhost:11434").replaceAll("/+$", "");
	private static final Path MODEL_FILE = FabricLoader.getInstance().getConfigDir()
			.resolve("PlzInputLocalModelName.txt");
	private static final String SYSTEM_PROMPT = """
			당신은 마인크래프트 싱글플레이 세계에서 플레이어를 돕는 동료 주민입니다.
			일반 채팅에 적힌 자연어 요청을 이해하고 주민이 직접 수행할 수 있는 행동만 선택하세요.
			반드시 아래 JSON 형식만 반환하세요:
			{"reply":"플레이어에게 보여줄 간결한 한국어 답변","action":"none|attack|mine|harvest|collect","target":"target id or any"}
			공격 요청은 action을 attack으로, target은 좀비라면 zombie처럼 마인크래프트 엔티티 ID의 영어 path로 설정하세요. 불특정 몹은 any를 사용합니다.
			블록을 부수라는 요청은 action을 mine으로 설정하세요. 특정 블록은 stone, oak_log 같은 영어 마인크래프트 블록 ID path로, 아무 블록은 any로 요청합니다.
			성숙한 작물을 수확하라는 요청은 action을 harvest로, 특정 작물은 wheat, carrot, potato 같은 블록 ID path로 설정하고 종류가 지정되지 않으면 any를 사용합니다.
			바닥에 떨어진 아이템을 가져오라는 요청은 action을 collect로, oak_log처럼 아이템 ID path 또는 any를 사용합니다.
			attack, mine, harvest, collect는 NPC가 실제로 이동하고 행동을 수행합니다. 대화만 필요한 메시지와 지원하지 않는 행동은 action을 none, target을 빈 문자열로 설정하고 가능한 한 간단한 한계를 설명하세요.
			어떤 상황에서도 마인크래프트 명령이나 셸 명령을 만들거나 실행하지 마세요.
			""";
	private static final String HELPCOM_PROMPT = """
			당신은 Minecraft 명령 작성 도우미입니다. 플레이어의 자연어 요청을 위해 실행 가능한 Minecraft Java Edition 명령을 생성하세요.
			반드시 아래 JSON만 반환하세요: {"explanation":"짧은 한국어 설명","commands":["/command"]}
			사용자가 요청한 기능을 수행하는 데 필요한 명령을 최대 8개까지 반환하세요. 명령은 실행되지 않고, 사용자가 검토 후 복사해 직접 입력합니다.
			명령에는 반드시 선행 슬래시(/)를 포함하세요. 요구가 모호하면 안전한 기본값을 선택하고 좌표나 월드에 큰 영향을 주는 요청이면 범위와 결과를 설명하세요.
			호스트 OS 명령, 파일 접근, 셸 명령, 외부 네트워크 요청은 출력하지 마세요. 유효한 마인크래프트 명령만 만드세요.
			""";
	private static final int MAX_HISTORY_MESSAGES = 12;
	private static final int MAX_HELP_COMMANDS = 8;
	private static final int MAX_HELP_COMMAND_LENGTH = 1024;
	private static final int MAX_HELP_PAYLOAD_LENGTH = 4096;
	private static final HttpClient HTTP_CLIENT = HttpClient.newBuilder()
			.connectTimeout(Duration.ofSeconds(5))
			.build();
	private static final Map<UUID, List<ChatMessage>> CONVERSATIONS = new HashMap<>();
	private static final Set<UUID> PENDING_REQUESTS = new HashSet<>();
	private static UUID selectedNpcId;

	private OllamaNpcClientFeature() {
	}

	public static void initialize() {
		try {
			loadConfiguredModel();
		} catch (IOException | IllegalArgumentException exception) {
			MyFirstMod.LOGGER.warn("Could not load Ollama model from {}", MODEL_FILE, exception);
		}
		ClientSendMessageEvents.ALLOW_COMMAND.register(command -> {
			String trimmed = command.strip();
			if (trimmed.equals("ollamahelp") || trimmed.startsWith("ollamahelp ")) {
				showHelp();
				return false;
			}
			if (trimmed.equals("ollamamodel") || trimmed.startsWith("ollamamodel ")) {
				String requestedModel = trimmed.length() == "ollamamodel".length()
						? ""
						: trimmed.substring("ollamamodel".length()).strip();
				if (requestedModel.isEmpty()) {
					showCurrentModel();
				} else {
					changeModel(requestedModel);
				}
				return false;
			}
			if (trimmed.equals("helpcom") || trimmed.startsWith("helpcom ")) {
				String prompt = trimmed.length() == "helpcom".length()
						? ""
						: trimmed.substring("helpcom".length()).strip();
				if (prompt.isBlank()) {
					showMessage("[HelpCom] `/helpcom` 뒤에 원하는 기능을 입력하세요.");
				} else {
					askForCommand(prompt);
				}
				return false;
			}
			return true;
		});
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
		if (!ClientPlayNetworking.canSend(OllamaNpcFeature.ActionPayload.TYPE)) {
			showMessage("[Ollama NPC] The server does not have companion action networking available.");
			return;
		}
		String model = getConfiguredModelOrReport();
		if (model == null) {
			return;
		}

		List<ChatMessage> history = CONVERSATIONS.computeIfAbsent(npcId, ignored -> new ArrayList<>());
		JsonArray messages = new JsonArray();
		messages.add(message("system", SYSTEM_PROMPT));
		messages.add(message("system", "Player name: " + minecraft.player.getName().getString()
				+ ". Companion UUID: " + npcId + "."));
		for (ChatMessage previous : history) {
			messages.add(message(previous.role(), previous.content()));
		}
		messages.add(message("user", prompt));

		PENDING_REQUESTS.add(npcId);
		showMessage("[Ollama NPC] Thinking...");
		sendRequest(messages, model)
				.whenComplete((response, failure) -> minecraft.execute(() -> {
					PENDING_REQUESTS.remove(npcId);
					if (failure != null) {
						MyFirstMod.LOGGER.warn("Could not reach Ollama at {}", OLLAMA_URL, failure);
						showMessage("[Ollama NPC] Could not reach Ollama at " + OLLAMA_URL + ".");
						return;
					}
					if (response.statusCode() < 200 || response.statusCode() >= 300) {
						showMessage("[Ollama NPC] Ollama returned HTTP " + response.statusCode()
								+ ". Check that model '" + model + "' is installed.");
						return;
					}

					try {
						JsonObject envelope = JsonParser.parseString(response.body()).getAsJsonObject();
						JsonObject result = JsonParser.parseString(
								envelope.getAsJsonObject("message").get("content").getAsString()).getAsJsonObject();
						String reply = result.get("reply").getAsString().strip();
						String action = result.get("action").getAsString().strip().toLowerCase(java.util.Locale.ROOT);
						String target = result.get("target").getAsString().strip();
						if (!List.of("none", "attack", "mine", "harvest", "collect").contains(action)
								|| target.length() > 64
								|| ((action.equals("attack") || action.equals("mine") || action.equals("harvest")
								|| action.equals("collect"))
								&& target.isBlank())) {
							throw new IllegalArgumentException("Invalid action response");
						}
						saveConversation(history, prompt, reply);
						if (!reply.isEmpty()) {
							showMessage("[Ollama NPC] " + reply);
						}
						if (npcId.equals(selectedNpcId)
								&& (action.equals("attack") || action.equals("mine") || action.equals("harvest")
								|| action.equals("collect"))) {
							ClientPlayNetworking.send(new OllamaNpcFeature.ActionPayload(
									npcId.toString(), action, target));
						}
					} catch (RuntimeException exception) {
						MyFirstMod.LOGGER.warn("Ollama returned an invalid companion instruction.", exception);
						showMessage("[Ollama NPC] I could not understand that response. Please try again.");
					}
				}));
	}

	private static void askForCommand(String prompt) {
		Minecraft minecraft = Minecraft.getInstance();
		if (PENDING_REQUESTS.contains(HELP_COM_REQUEST_ID)) {
			showMessage("[HelpCom] 이전 명령을 만드는 중입니다. 잠시 기다려 주세요.");
			return;
		}
		String model = getConfiguredModelOrReport();
		if (model == null) {
			return;
		}

		JsonArray messages = new JsonArray();
		messages.add(message("system", HELPCOM_PROMPT));
		messages.add(message("user", prompt));
		PENDING_REQUESTS.add(HELP_COM_REQUEST_ID);
		showMessage("[HelpCom] 로컬 Ollama가 명령을 작성하고 있습니다...");
		sendRequest(messages, model).whenComplete((response, failure) -> minecraft.execute(() -> {
			PENDING_REQUESTS.remove(HELP_COM_REQUEST_ID);
			if (failure != null) {
				MyFirstMod.LOGGER.warn("Could not reach Ollama at {}", OLLAMA_URL, failure);
				showMessage("[HelpCom] Ollama에 연결하지 못했습니다: " + OLLAMA_URL);
				return;
			}
			if (response.statusCode() < 200 || response.statusCode() >= 300) {
				showMessage("[HelpCom] Ollama HTTP 오류 " + response.statusCode()
						+ ". 모델 '" + model + "'이 설치되어 있는지 확인하세요.");
				return;
			}

			try {
				JsonObject envelope = JsonParser.parseString(response.body()).getAsJsonObject();
				JsonObject result = JsonParser.parseString(
						envelope.getAsJsonObject("message").get("content").getAsString()).getAsJsonObject();
				String explanation = result.get("explanation").getAsString().strip();
				JsonArray commandArray = result.getAsJsonArray("commands");
				if (commandArray == null || commandArray.isEmpty() || commandArray.size() > MAX_HELP_COMMANDS) {
					throw new IllegalArgumentException("Invalid command count");
				}
				List<String> commands = new ArrayList<>();
				for (int index = 0; index < commandArray.size(); index++) {
					String command = commandArray.get(index).getAsString().strip();
					if (command.isEmpty() || command.length() > MAX_HELP_COMMAND_LENGTH
							|| command.indexOf('\n') >= 0 || command.indexOf('\r') >= 0) {
						throw new IllegalArgumentException("Invalid generated command");
					}
					commands.add(command.startsWith("/") ? command : "/" + command);
				}
				String copyText = String.join("\n", commands);
				if (copyText.getBytes(java.nio.charset.StandardCharsets.UTF_8).length > MAX_HELP_PAYLOAD_LENGTH) {
					throw new IllegalArgumentException("Generated commands exceed the copy limit");
				}
				showHelpComResult(explanation, copyText);
			} catch (RuntimeException exception) {
				MyFirstMod.LOGGER.warn("Ollama returned an invalid helpcom response.", exception);
				showMessage("[HelpCom] 명령 응답을 읽을 수 없습니다. 다시 요청해 주세요.");
			}
		}));
	}

	private static java.util.concurrent.CompletableFuture<HttpResponse<String>> sendRequest(
			JsonArray messages, String model) {
		JsonObject requestBody = new JsonObject();
		requestBody.addProperty("model", model);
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
			return java.util.concurrent.CompletableFuture.failedFuture(exception);
		}
		return HTTP_CLIENT.sendAsync(request, HttpResponse.BodyHandlers.ofString());
	}

	private static String getConfiguredModelOrReport() {
		try {
			return loadConfiguredModel();
		} catch (IOException | IllegalArgumentException exception) {
			MyFirstMod.LOGGER.warn("Could not read the Ollama model configuration at {}", MODEL_FILE, exception);
			showMessage("[Ollama] 모델 설정을 읽지 못했습니다. config/PlzInputLocalModelName.txt 파일을 확인하세요.");
			return null;
		}
	}

	private static String loadConfiguredModel() throws IOException {
		if (Files.notExists(MODEL_FILE)) {
			Files.createDirectories(MODEL_FILE.getParent());
			Files.writeString(MODEL_FILE, DEFAULT_MODEL + System.lineSeparator(), StandardCharsets.UTF_8);
		}
		String configuredModel = Files.readString(MODEL_FILE, StandardCharsets.UTF_8).strip();
		if (!isValidModelName(configuredModel)) {
			throw new IllegalArgumentException("The model name must be one non-empty token of at most 128 characters.");
		}
		return configuredModel;
	}

	private static boolean isValidModelName(String model) {
		return !model.isBlank()
				&& model.length() <= 128
				&& model.chars().noneMatch(Character::isWhitespace)
				&& model.chars().noneMatch(Character::isISOControl);
	}

	private static void changeModel(String requestedModel) {
		String model = requestedModel.strip();
		if (!isValidModelName(model)) {
			showMessage("[Ollama] 모델 이름은 공백 없이 128자 이내로 입력하세요. 예: /ollamamodel gemma4:e4b-mlx");
			return;
		}
		try {
			Files.createDirectories(MODEL_FILE.getParent());
			Files.writeString(MODEL_FILE, model + System.lineSeparator(), StandardCharsets.UTF_8);
			showMessage("[Ollama] 모델을 '" + model + "'로 변경했습니다. 설정 파일에도 저장했습니다.");
		} catch (IOException exception) {
			MyFirstMod.LOGGER.warn("Could not save Ollama model '{}' to {}", model, MODEL_FILE, exception);
			showMessage("[Ollama] 모델 파일을 저장하지 못해 변경하지 않았습니다.");
		}
	}

	private static void showCurrentModel() {
		String model = getConfiguredModelOrReport();
		if (model != null) {
			showMessage("[Ollama] 현재 모델: " + model + " | 변경: /ollamamodel <모델이름>");
		}
	}

	private static void showHelp() {
		showMessage("=== My First Mod 사용 안내 ===");
		showMessage("Ollama 준비: Ollama를 실행하고 `ollama pull gemma4:e4b-mlx`로 기본 모델을 설치하세요.");
		showMessage("동료 만들기: 주민 이름을 `Ollama NPC`로 지정한 뒤 우클릭해 등록하세요.");
		showMessage("동료에게 말하기: 주민을 선택한 상태로 일반 채팅에 자연어 요청을 입력하세요. Shift+우클릭으로 선택 해제.");
		showMessage("동료 행동: 주변 적대 몹 공격, 블록 하나 채굴, 익은 작물 하나 수확, 바닥 아이템 줍기를 요청할 수 있습니다.");
		showMessage("동료는 관리자 명령을 실행하지 않습니다. 요청하지 않은 행동은 자동으로 시작하지 않습니다.");
		showMessage("명령 도움: `/helpcom <원하는 기능>` 예: `/helpcom 주변 5칸을 유리로 채우기` — 생성된 명령을 확인·복사해 직접 실행하세요.");
		showMessage("모델 파일: `config/PlzInputLocalModelName.txt`에 모델 이름을 한 줄로 입력하면 다음 요청부터 적용됩니다.");
		showMessage("모델 변경/확인: `/ollamamodel <모델이름>` / `/ollamamodel`");
		showMessage("번개 막대: 들고 일반 우클릭하면 조준 위치에 번개를 부릅니다. 웅크리고 우클릭하면 Zeus Leap 도약·착지 충격파를 사용합니다.");
		showMessage("네더의 별: 우클릭으로 Storm Sovereign을 소환하거나 사냥터 모서리를 지정합니다. 사냥터 관리는 `/hunting` 명령을 사용하세요.");
		showMessage("사냥 명령: `/hunting status`, `/hunting list`, `/hunting cancel` — 자세한 설정은 docs/features/hunting-system.md를 확인하세요.");
		showMessage("정전기 오라: 접속 중인 플레이어 주변의 적대 엔티티에 지속적으로 피해를 줍니다.");
		showMessage("참고: Ollama 요청은 이 클라이언트에서 설정된 Ollama URL로 전송됩니다. `/helpcom` 명령은 자동 실행되지 않으니 직접 확인하세요.");
	}

	private static void showHelpComResult(String explanation, String commands) {
		Minecraft minecraft = Minecraft.getInstance();
		if (minecraft.player == null) {
			return;
		}
		Component message = Component.literal("[HelpCom] ")
				.withStyle(ChatFormatting.GOLD)
				.append(Component.literal(explanation + "\n").withStyle(ChatFormatting.WHITE))
				.append(Component.literal(commands + "\n").withStyle(ChatFormatting.GRAY))
				.append(Component.literal("[복사하기]")
						.withStyle(style -> style
								.withColor(ChatFormatting.GREEN)
								.withUnderlined(true)
								.withClickEvent(new ClickEvent.CopyToClipboard(commands))
								.withHoverEvent(new HoverEvent.ShowText(
										Component.literal("클릭하면 명령을 클립보드에 복사합니다.")))));
		minecraft.player.sendSystemMessage(message);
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

	private static final UUID HELP_COM_REQUEST_ID = new UUID(0L, 0L);

	private record ChatMessage(String role, String content) {
	}
}
