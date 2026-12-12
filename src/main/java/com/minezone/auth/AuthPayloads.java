package com.minezone.auth;

import io.netty.buffer.ByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;

import java.util.ArrayList;
import java.util.List;

public final class AuthPayloads {
    private AuthPayloads() {
    }

    /** server -> client. modes: REGISTER, LOGIN, LOGIN_2FA, SHOW_2FA, OK */
    public record State(String mode, String message, String secret) implements CustomPacketPayload {
        public static final Type<State> TYPE = new Type<>(ResourceLocation.fromNamespaceAndPath(MinezoneAuth.MODID, "auth_state"));
        public static final StreamCodec<ByteBuf, State> CODEC = StreamCodec.composite(
                ByteBufCodecs.STRING_UTF8, State::mode,
                ByteBufCodecs.STRING_UTF8, State::message,
                ByteBufCodecs.STRING_UTF8, State::secret,
                State::new);

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    /** client -> server. modes: REGISTER, LOGIN, LOGIN_2FA, CLOSE */
    public record Submit(String mode, String password, String confirm, String code) implements CustomPacketPayload {
        public static final Type<Submit> TYPE = new Type<>(ResourceLocation.fromNamespaceAndPath(MinezoneAuth.MODID, "auth_submit"));
        public static final StreamCodec<ByteBuf, Submit> CODEC = StreamCodec.composite(
                ByteBufCodecs.STRING_UTF8, Submit::mode,
                ByteBufCodecs.STRING_UTF8, Submit::password,
                ByteBufCodecs.STRING_UTF8, Submit::confirm,
                ByteBufCodecs.STRING_UTF8, Submit::code,
                Submit::new);

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    /** client -> server: запрос переключения «мирного режима» мобов */
    public record PacifyToggle(boolean ignored) implements CustomPacketPayload {
        public static final Type<PacifyToggle> TYPE = new Type<>(ResourceLocation.fromNamespaceAndPath(MinezoneAuth.MODID, "pacify_toggle"));
        public static final StreamCodec<ByteBuf, PacifyToggle> CODEC = StreamCodec.composite(
                ByteBufCodecs.BOOL, PacifyToggle::ignored,
                PacifyToggle::new);

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    /** server -> client: текущее состояние «мирного режима» мобов */
    public record PacifyState(boolean on) implements CustomPacketPayload {
        public static final Type<PacifyState> TYPE = new Type<>(ResourceLocation.fromNamespaceAndPath(MinezoneAuth.MODID, "pacify_state"));
        public static final StreamCodec<ByteBuf, PacifyState> CODEC = StreamCodec.composite(
                ByteBufCodecs.BOOL, PacifyState::on,
                PacifyState::new);

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    /** запись манифеста клиентских файлов. Формат менять нельзя — старые клиенты! */
    public record FileEntry(String name, long size, String sha1) {
        public static final StreamCodec<ByteBuf, FileEntry> CODEC = StreamCodec.composite(
                ByteBufCodecs.STRING_UTF8, FileEntry::name,
                ByteBufCodecs.VAR_LONG, FileEntry::size,
                ByteBufCodecs.STRING_UTF8, FileEntry::sha1,
                FileEntry::new);
    }

    /** server -> client: манифест файлов для автообновления клиента */
    public record FileList(String serverVersion, List<FileEntry> entries) implements CustomPacketPayload {
        public static final Type<FileList> TYPE = new Type<>(ResourceLocation.fromNamespaceAndPath(MinezoneAuth.MODID, "client_file_list"));
        public static final StreamCodec<ByteBuf, FileList> CODEC = StreamCodec.composite(
                ByteBufCodecs.STRING_UTF8, FileList::serverVersion,
                ByteBufCodecs.collection(ArrayList::new, FileEntry.CODEC), FileList::entries,
                FileList::new);

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    /** server -> client: сервер переехал — показать экран с адресом и кнопкой «Скопировать» */
    public record MigrationNotice(String address, String message) implements CustomPacketPayload {
        public static final Type<MigrationNotice> TYPE = new Type<>(ResourceLocation.fromNamespaceAndPath(MinezoneAuth.MODID, "migration_notice"));
        public static final StreamCodec<ByteBuf, MigrationNotice> CODEC = StreamCodec.composite(
                ByteBufCodecs.STRING_UTF8, MigrationNotice::address,
                ByteBufCodecs.STRING_UTF8, MigrationNotice::message,
                MigrationNotice::new);

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    /** client -> server: запрос описаний файлов обновления (старые клиенты его не шлют) */
    public record InfoRequest(boolean ignored) implements CustomPacketPayload {
        public static final Type<InfoRequest> TYPE = new Type<>(ResourceLocation.fromNamespaceAndPath(MinezoneAuth.MODID, "client_file_info_request"));
        public static final StreamCodec<ByteBuf, InfoRequest> CODEC = StreamCodec.composite(
                ByteBufCodecs.BOOL, InfoRequest::ignored,
                InfoRequest::new);

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    /** server -> client: описание файла обновления (что за мод и зачем) */
    public record InfoEntry(String name, String title, String desc) {
        public static final StreamCodec<ByteBuf, InfoEntry> CODEC = StreamCodec.composite(
                ByteBufCodecs.STRING_UTF8, InfoEntry::name,
                ByteBufCodecs.STRING_UTF8, InfoEntry::title,
                ByteBufCodecs.STRING_UTF8, InfoEntry::desc,
                InfoEntry::new);
    }

    /** server -> client: описания файлов обновления (только в ответ на InfoRequest) */
    public record InfoList(List<InfoEntry> entries) implements CustomPacketPayload {
        public static final Type<InfoList> TYPE = new Type<>(ResourceLocation.fromNamespaceAndPath(MinezoneAuth.MODID, "client_file_info"));
        public static final StreamCodec<ByteBuf, InfoList> CODEC = StreamCodec.composite(
                ByteBufCodecs.collection(ArrayList::new, InfoEntry.CODEC), InfoList::entries,
                InfoList::new);

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    /** client -> server: запрос файла из манифеста */
    public record FileRequest(String name) implements CustomPacketPayload {
        public static final Type<FileRequest> TYPE = new Type<>(ResourceLocation.fromNamespaceAndPath(MinezoneAuth.MODID, "client_file_request"));
        public static final StreamCodec<ByteBuf, FileRequest> CODEC = StreamCodec.composite(
                ByteBufCodecs.STRING_UTF8, FileRequest::name,
                FileRequest::new);

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    /** server -> client: чанк файла (64 КБ) */
    public record FileChunk(String name, int index, int total, byte[] data) implements CustomPacketPayload {
        public static final Type<FileChunk> TYPE = new Type<>(ResourceLocation.fromNamespaceAndPath(MinezoneAuth.MODID, "client_file_chunk"));
        public static final StreamCodec<ByteBuf, FileChunk> CODEC = StreamCodec.composite(
                ByteBufCodecs.STRING_UTF8, FileChunk::name,
                ByteBufCodecs.VAR_INT, FileChunk::index,
                ByteBufCodecs.VAR_INT, FileChunk::total,
                ByteBufCodecs.BYTE_ARRAY, FileChunk::data,
                FileChunk::new);

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    /** server -> client: файл завершён (ok=false — ошибка/отказ) */
    public record FileDone(String name, boolean ok, String message) implements CustomPacketPayload {
        public static final Type<FileDone> TYPE = new Type<>(ResourceLocation.fromNamespaceAndPath(MinezoneAuth.MODID, "client_file_done"));
        public static final StreamCodec<ByteBuf, FileDone> CODEC = StreamCodec.composite(
                ByteBufCodecs.STRING_UTF8, FileDone::name,
                ByteBufCodecs.BOOL, FileDone::ok,
                ByteBufCodecs.STRING_UTF8, FileDone::message,
                FileDone::new);

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    /** запись региона-государства. points — плоский список [x0,z0,x1,z1,...] */
    public record RegionInfo(String name, int color, String owner, List<String> citizens, List<Integer> points) {
        public static final StreamCodec<ByteBuf, RegionInfo> CODEC = StreamCodec.composite(
                ByteBufCodecs.STRING_UTF8, RegionInfo::name,
                ByteBufCodecs.VAR_INT, RegionInfo::color,
                ByteBufCodecs.STRING_UTF8, RegionInfo::owner,
                ByteBufCodecs.collection(ArrayList::new, ByteBufCodecs.STRING_UTF8), RegionInfo::citizens,
                ByteBufCodecs.collection(ArrayList::new, ByteBufCodecs.VAR_INT), RegionInfo::points,
                RegionInfo::new);
    }

    /** server -> client: полный список регионов (при входе и при изменениях) */
    public record RegionList(List<RegionInfo> regions) implements CustomPacketPayload {
        public static final Type<RegionList> TYPE = new Type<>(ResourceLocation.fromNamespaceAndPath(MinezoneAuth.MODID, "region_list"));
        public static final StreamCodec<ByteBuf, RegionList> CODEC = StreamCodec.composite(
                ByteBufCodecs.collection(ArrayList::new, RegionInfo.CODEC), RegionList::regions,
                RegionList::new);

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    /** server -> client: игрок сменил территорию (пустое имя = покинул) */
    public record RegionEnter(String name, int color) implements CustomPacketPayload {
        public static final Type<RegionEnter> TYPE = new Type<>(ResourceLocation.fromNamespaceAndPath(MinezoneAuth.MODID, "region_enter"));
        public static final StreamCodec<ByteBuf, RegionEnter> CODEC = StreamCodec.composite(
                ByteBufCodecs.STRING_UTF8, RegionEnter::name,
                ByteBufCodecs.VAR_INT, RegionEnter::color,
                RegionEnter::new);

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    /** server -> client: черновик границы админа (пустое имя = черновика нет) */
    public record RegionDraft(String name, int color, List<Integer> points) implements CustomPacketPayload {
        public static final Type<RegionDraft> TYPE = new Type<>(ResourceLocation.fromNamespaceAndPath(MinezoneAuth.MODID, "region_draft"));
        public static final StreamCodec<ByteBuf, RegionDraft> CODEC = StreamCodec.composite(
                ByteBufCodecs.STRING_UTF8, RegionDraft::name,
                ByteBufCodecs.VAR_INT, RegionDraft::color,
                ByteBufCodecs.collection(ArrayList::new, ByteBufCodecs.VAR_INT), RegionDraft::points,
                RegionDraft::new);

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    /** client -> server: клик по блоку в режиме выделения границы (remove=true — убрать последнюю точку) */
    public record RegionPoint(int x, int z, boolean remove) implements CustomPacketPayload {
        public static final Type<RegionPoint> TYPE = new Type<>(ResourceLocation.fromNamespaceAndPath(MinezoneAuth.MODID, "region_point"));
        public static final StreamCodec<ByteBuf, RegionPoint> CODEC = StreamCodec.composite(
                ByteBufCodecs.VAR_INT, RegionPoint::x,
                ByteBufCodecs.VAR_INT, RegionPoint::z,
                ByteBufCodecs.BOOL, RegionPoint::remove,
                RegionPoint::new);

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    /** server -> client: показать/скрыть стены границ в мире */
    public record RegionBorders(boolean on) implements CustomPacketPayload {
        public static final Type<RegionBorders> TYPE = new Type<>(ResourceLocation.fromNamespaceAndPath(MinezoneAuth.MODID, "region_borders"));
        public static final StreamCodec<ByteBuf, RegionBorders> CODEC = StreamCodec.composite(
                ByteBufCodecs.BOOL, RegionBorders::on,
                RegionBorders::new);

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    /** client -> server: действие с черновиком из экрана-редактора ("done", "cancel") */
    public record RegionAction(String action) implements CustomPacketPayload {
        public static final Type<RegionAction> TYPE = new Type<>(ResourceLocation.fromNamespaceAndPath(MinezoneAuth.MODID, "region_action"));
        public static final StreamCodec<ByteBuf, RegionAction> CODEC = StreamCodec.composite(
                ByteBufCodecs.STRING_UTF8, RegionAction::action,
                RegionAction::new);

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }
}
