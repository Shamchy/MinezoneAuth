package com.minezone.auth;

import com.minezone.auth.client.ClientPacketHandler;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;
import net.neoforged.neoforge.network.registration.PayloadRegistrar;

@EventBusSubscriber(modid = MinezoneAuth.MODID, bus = EventBusSubscriber.Bus.MOD)
public final class AuthNetSetup {
    private AuthNetSetup() {
    }

    @SubscribeEvent
    public static void register(RegisterPayloadHandlersEvent event) {
        PayloadRegistrar registrar = event.registrar("1");
        // Оба канала регистрируются на обеих сторонах:
        // playToServer — сервер принимает, playToClient — сервер отправляет.
        // Обработчики вызываются только на своей стороне.
        registrar.playToServer(AuthPayloads.Submit.TYPE, AuthPayloads.Submit.CODEC, ServerPacketHandler::handleSubmit);
        registrar.playToServer(AuthPayloads.PacifyToggle.TYPE, AuthPayloads.PacifyToggle.CODEC, ServerPacketHandler::handlePacifyToggle);
        registrar.playToServer(AuthPayloads.FileRequest.TYPE, AuthPayloads.FileRequest.CODEC, ServerPacketHandler::handleFileRequest);
        // Запрос описаний обновления: старые серверы его не знают — регистрируем опционально,
        // чтобы новые клиенты могли ходить и на старые серверы без дисконнекта.
        registrar.optional().playToServer(AuthPayloads.InfoRequest.TYPE, AuthPayloads.InfoRequest.CODEC, ServerPacketHandler::handleInfoRequest);
        // Клики по блокам в режиме выделения границы: старые клиенты их не шлют — опционально.
        registrar.optional().playToServer(AuthPayloads.RegionPoint.TYPE, AuthPayloads.RegionPoint.CODEC, ServerPacketHandler::handleRegionPoint);
        // Действия из экрана-редактора карты (done/cancel) — тоже опционально.
        registrar.optional().playToServer(AuthPayloads.RegionAction.TYPE, AuthPayloads.RegionAction.CODEC, ServerPacketHandler::handleRegionAction);
        registrar.playToClient(AuthPayloads.State.TYPE, AuthPayloads.State.CODEC, (payload, context) ->
                context.enqueueWork(() -> ClientPacketHandler.handleState(payload, context)));
        registrar.playToClient(AuthPayloads.PacifyState.TYPE, AuthPayloads.PacifyState.CODEC, (payload, context) ->
                context.enqueueWork(() -> ClientPacketHandler.handlePacifyState(payload, context)));
        registrar.playToClient(AuthPayloads.FileList.TYPE, AuthPayloads.FileList.CODEC, (payload, context) ->
                context.enqueueWork(() -> ClientPacketHandler.handleFileList(payload, context)));
        registrar.playToClient(AuthPayloads.FileChunk.TYPE, AuthPayloads.FileChunk.CODEC, (payload, context) ->
                context.enqueueWork(() -> ClientPacketHandler.handleFileChunk(payload, context)));
        registrar.playToClient(AuthPayloads.FileDone.TYPE, AuthPayloads.FileDone.CODEC, (payload, context) ->
                context.enqueueWork(() -> ClientPacketHandler.handleFileDone(payload, context)));
        // Описания файлов: старые клиенты не регистрируют этот пакет — optional, иначе дисконнект.
        registrar.optional().playToClient(AuthPayloads.InfoList.TYPE, AuthPayloads.InfoList.CODEC, (payload, context) ->
                context.enqueueWork(() -> ClientPacketHandler.handleInfoList(payload, context)));
        // Уведомление о переезде сервера: старые клиенты его не знают (optional) — их сервер сам выкинет таймером.
        registrar.optional().playToClient(AuthPayloads.MigrationNotice.TYPE, AuthPayloads.MigrationNotice.CODEC, (payload, context) ->
                context.enqueueWork(() -> ClientPacketHandler.handleMigrationNotice(payload, context)));
        // Новые пакеты регионов регистрируем ОПЦИОНАЛЬНО: клиенты старых версий
        // (1.0.8 и ниже) их не имеют, и обязательная регистрация не давала им
        // подключиться («Incompatible client! Please use NeoForge ...»).
        registrar.optional().playToClient(AuthPayloads.RegionList.TYPE, AuthPayloads.RegionList.CODEC, (payload, context) ->
                context.enqueueWork(() -> ClientPacketHandler.handleRegionList(payload, context)));
        registrar.optional().playToClient(AuthPayloads.RegionEnter.TYPE, AuthPayloads.RegionEnter.CODEC, (payload, context) ->
                context.enqueueWork(() -> ClientPacketHandler.handleRegionEnter(payload, context)));
        registrar.optional().playToClient(AuthPayloads.RegionDraft.TYPE, AuthPayloads.RegionDraft.CODEC, (payload, context) ->
                context.enqueueWork(() -> ClientPacketHandler.handleRegionDraft(payload, context)));
        registrar.optional().playToClient(AuthPayloads.RegionBorders.TYPE, AuthPayloads.RegionBorders.CODEC, (payload, context) ->
                context.enqueueWork(() -> ClientPacketHandler.handleRegionBorders(payload, context)));
    }
}
