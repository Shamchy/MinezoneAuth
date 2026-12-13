> [!IMPORTANT]
> **MinezoneAuth переехал в [MineZone-Mods/minezone-auth](https://github.com/MineZone-Mods/minezone-auth).**
> Актуальный код и разработка находятся в новом приватном репозитории. Для доступа обратитесь к владельцу. Здесь публикуется копия исходников после успешной сборки.

# Minezone Auth

Мод авторизации и автообновления для сервера Minezone (NeoForge 1.21.1).

## Две главные функции

| Функция | Серверная часть | Клиентская часть |
|---|---|---|
| **Пароли и 2FA** | `AuthManager`, `CryptoUtil`, `AuthCommands` | `AuthScreen`, `QrUtil` |
| **Автообновление клиента** | `ServerUpdates` | `client/PreflightScreen`, `early/Installer` |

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
| `early/UpdatePeer` | клиент | Сверяет манифест и скачивает файлы до входа в мир |
| `client/PreflightScreen` | клиент | Показывает обновления, прогресс и выбор перезапуска |
| `early/Installer` | клиент | После закрытия игры проверяет файлы, сохраняет старые версии и устанавливает обновления |
| `client/LegacyScripts` | клиент | При запуске убирает распознанные BAT-файлы старого обновлятора |

Для клиентов 1.3.5 сохранена доставка обновлений после входа. Механизм перезапуска определяет установленная версия клиента.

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

Для Minecraft 1.21.1 и NeoForge 21.1.268 требуется JDK 21.

```sh
./gradlew build jarJar
```

В Windows используйте `gradlew.bat build jarJar`. Артефакты сборки находятся в `build/libs/`.

