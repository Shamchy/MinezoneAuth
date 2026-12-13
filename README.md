> [!IMPORTANT]
> **MinezoneAuth переехал в [KedrikFeeD/minezone-auth](https://github.com/KedrikFeeD/minezone-auth).**
> Актуальный код и разработка находятся в новом приватном репозитории. Для доступа обратитесь к владельцу. Здесь публикуется копия исходников после успешной сборки.

# Minezone Auth

Мод авторизации и автообновления для сервера Minezone (NeoForge 1.21.1).

## Две главные функции

| Функция | Серверная часть | Клиентская часть |
|---|---|---|
| **Пароли и 2FA** | `AuthManager`, `CryptoUtil`, `AuthCommands` | `AuthScreen`, `QrUtil` |
| **Автообновление клиента** | `ServerUpdates` | `client/ClientUpdates`, `UpdateScreen` |

Плюс бонусы: границы государств (`Regions`, `client/ClientRegions`), ворота переезда (`MigrationGate`, `MigrationScreen`), мирный режим мобов (`Pacify`).

## Структура файлов

### Общие
| Файл | Что делает |
|---|---|
| `MinezoneAuth` | Точка входа мода (MODID, логгер) |
| `AuthPayloads` | ВСЕ сетевые пакеты (auth + update + regions) |
| `AuthNetSetup` | Регистрация каналов пакетов |
| `AuthEvents` | Серверные события: вход/выход/тик/чат, запуск загрузки систем |
| `ServerPacketHandler` | Приём пакетов ОТ клиента на сервере |
| `client/ClientPacketHandler` | Приём пакетов ОТ сервера на клиенте |

### Пароли и 2FA
| Файл | Сторона | Что делает |
|---|---|---|
| `AuthManager` | сервер | Аккаунты, пароли, 2FA, сессии (7 дней по IP), admins/owner |
| `CryptoUtil` | сервер | PBKDF2-хэши паролей, TOTP-коды (RFC 6238), Base32 |
| `AuthCommands` | сервер | Команды управления аккаунтами |
| `client/AuthScreen` | клиент | Окно входа/регистрации/2FA |
| `client/QrUtil` | клиент | Генерация QR-кода для 2FA (ZXing) |

Файлы данных (в `config/minezoneauth/` на сервере): `accounts.json` (аккаунты), `admins.txt`, `owner.txt`, `pacify.json`.

### Автообновление клиента
| Файл | Сторона | Что делает |
|---|---|---|
| `ServerUpdates` | сервер | Сканирует `config/minezoneauth/client-updates/`, шлёт манифест и чанки файлов |
| `client/ClientUpdates` | клиент | Сверяет `mods/` с манифестом, качает в `mods/.updates/`, готовит `update-mods.bat` + автоперезапуск |
| `client/UpdateScreen` | клиент | Окно обязательного обновления (скачать/описания/отсчёт) |

Описания файлов для окна обновления: `config/minezoneauth/updates-info.json`.

### Прочее
| Файл | Что делает |
|---|---|
| `MigrationGate` / `client/MigrationScreen` | Ворота «сервер переехал» (экран с новым адресом) |
| `Regions`, `RegionsCommands`, `BlueMapRegions`, `JourneyMapRegions` | Государства и границы (сервер) |
| `client/ClientRegions`, `client/RegionMapScreen`, `client/JmOverlays`, `client/JmRegionEditor` | Границы на клиенте и редактор карты |
| `client/ClientEvents`, `client/ClientKeys` | Клиентские события и клавиши |
| `Pacify` | Мирный режим мобов для владельца |
| `OwnerPrivacy` | Приватность владельца (лог команд) |

## Сборка

```
gradlew build
```

Готовые jar'ы — в `build/libs/`:
- `minezoneauth-<версия>-all.jar` — полный (ZXing внутри), ставится и клиенту, и серверу
- `minezoneauth-<версия>.jar` — тонкий (ZXing нужен отдельно)

## Выпуск новой версии

1. Поднять `mod_version` в `gradle.properties`
2. `gradlew build`
3. Залить jar'ы в GitHub Release (тег `v<версия>`)
4. На серверах: `mods/` + `config/minezoneauth/client-updates/` (игрокам) + запись в `updates-info.json` → перезапуск

