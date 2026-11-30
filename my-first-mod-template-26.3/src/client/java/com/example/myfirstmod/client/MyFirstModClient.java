package com.example.myfirstmod.client;

import com.example.myfirstmod.feature.k2rifle.K2RifleClientFeature;
import com.example.myfirstmod.feature.ollamanpc.OllamaNpcClientFeature;
import net.fabricmc.api.ClientModInitializer;

public class MyFirstModClient implements ClientModInitializer {
	@Override
	public void onInitializeClient() {
		OllamaNpcClientFeature.initialize();
		K2RifleClientFeature.initialize();
	}
}