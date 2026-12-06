# Burmalda AI Assistant

## Подготовка

Запустите Docker Desktop. Команды выполняются из корня проекта.

```sh
cp -n .env.example .env
```

Для Telegram заполните в `.env` поля `TELEGRAM_BOT_TOKEN` и `TELEGRAM_ALLOWED_PEER_ID`.

## Установка модели

Скачайте Ollama:
| ОС | Установка |
|---|---|
| **Windows** | Скачать [установщик](https://ollama.com/download/windows), запустить и пройти установку. Ollama работает в фоне; команды доступны в PowerShell. |
| **macOS** | Скачать [приложение](https://ollama.com/download/mac), перенести в `Applications` и открыть. При запросе разрешить установку команды `ollama`. |
| **Linux** | Выполните команду ниже |

Команда для Linux:
```
curl -fsSL https://ollama.com/install.sh | sh
```

В нашей конфигурации Ollama и модель запускаются локально у каждого участника, а LiteLLM — в Docker.
```
ollama pull <имя-модели>
```

В нашем проекте будет использоваться Qwen 3.5 на 4b параметров поэтому команда будет следующая:
```
ollama pull qwen3.5:4b
```

Вы можете использовать любую другую LLM под ваши требования и/или системные возможности.

### Размер контекстного окна

В настройках Ollama укажите размер контекста 16384. После первого запроса команда `ollama ps` покажет выделенное окно в колонке `CONTEXT`.
Укажите это же число в `AGENT_CONTEXT_WINDOW` в файле `.env`. Ядро резервирует `AGENT_MAX_OUTPUT_TOKENS` токенов на ответ и `AGENT_SAFETY_MARGIN` на погрешность счётчика.
При стандартных значениях для входа доступно 16384 − 1500 − 900 = 13984 токена. Чтобы применить изменения, выполните `docker compose up -d --build backend`.

Перед каждым вызовом модели ядро проверяет сообщения и описания инструментов через LiteLLM. При переполнении ядро сворачивает старые сообщения в резюме по инструкции из `skills/context-compaction/SKILL.md`. История в интерфейсах сохраняется полностью. Ядро проверяет размер каждого запроса на сжатие, обрабатывает историю порциями и старается оставить ⅛ входного бюджета свободной. Текущий ход и группы вызовов инструментов с результатами сохраняются целиком. Если обязательная часть или неделимая группа не помещается, в чате появляется «Контекст переполнен».

## LLM-шлюз

В `.env` укажите установленную модель с префиксом `ollama_chat/` и токен доступа в шлюз:

```dotenv
LITELLM_MODEL=ollama_chat/qwen3.5:4b
LITELLM_PORT=4000
```

Шлюзу нужен ключ доступа. Каждый участник один раз генерирует свой ключ следующей командой.

macOS / Linux:

```sh
echo "LITELLM_MASTER_KEY=sk-$(openssl rand -hex 32)"
```

Windows (PowerShell):

```powershell
$bytes = New-Object byte[] 32
$rng = [System.Security.Cryptography.RandomNumberGenerator]::Create()
$rng.GetBytes($bytes)
"LITELLM_MASTER_KEY=sk-" + [BitConverter]::ToString($bytes).Replace('-', '').ToLowerInvariant()
$rng.Dispose()
```

Скопируйте выведенную строку целиком в `.env`, заменив существующую строку `LITELLM_MASTER_KEY=`, если она есть. Команда только выводит ключ, файл не меняет. Не коммитьте ключ.

Если шлюз уже запускался, примените ключ:

```sh
docker compose up -d --force-recreate litellm backend
```

В запросах к шлюзу передавайте заголовок `Authorization: Bearer <значение LITELLM_MASTER_KEY>`.

Разрешите Ollama принимать подключения из Docker:

**macOS:** выполните команду и перезапустите приложение Ollama. После перезагрузки Mac команду может потребоваться повторить.

```sh
launchctl setenv OLLAMA_HOST "0.0.0.0:11434"
```

**Windows (PowerShell):** закройте Ollama в трее, выполните команду и откройте Ollama через «Пуск».

```powershell
[Environment]::SetEnvironmentVariable("OLLAMA_HOST", "0.0.0.0:11434", "User")
```

**Linux (systemd):** выполните `sudo systemctl edit ollama.service` и добавьте:

```ini
[Service]
Environment="OLLAMA_HOST=0.0.0.0:11434"
```

```sh
sudo systemctl daemon-reload
sudo systemctl restart ollama
```

`0.0.0.0` разрешает подключения через все сетевые интерфейсы, включая локальную сеть. Не открывайте порт `11434` в интернет.

Шлюз запускается вместе с проектом. Отдельный запуск и применение изменений `.env` или конфига:

```sh
docker compose up -d --force-recreate litellm
docker compose logs -f litellm
```

Для ядра в Docker: `POST http://litellm:4000/v1/chat/completions`; с компьютера: `POST http://localhost:4000/v1/chat/completions` (или порт `LITELLM_PORT`). В теле запроса используйте `"model": "burmalda"`, историю передавайте в `messages`, инструменты — в `tools`. Ядро уже отправляет запросы в шлюз. В `messages` передаётся история текущей сессии в хронологическом порядке, затем новое сообщение пользователя. История хранится в памяти бэкенда и сбрасывается при его перезапуске. Таймаут задаётся через `LLM_TIMEOUT_SECONDS` (по умолчанию 120 секунд), имя модели шлюза — через `LLM_MODEL` (по умолчанию `burmalda`).

## Запуск

#### Backend + Web + LiteLLM
```sh
docker compose up --build -d
```

#### Backend + Web + LiteLLM + Telegram
```sh
docker compose --profile telegram up --build -d
```

Web: http://localhost:3000. API: http://localhost:8080.

#### Backend + Web + LiteLLM + Telegram + Telemetry
```sh
docker compose --profile telegram --profile observability up --build -d
```

## Перезапуск всего проекта

```sh
docker compose --profile telegram --profile observability down
docker compose --profile telegram up --build -d
```

## Отдельный сервис

Вместо `backend` можно указать `web`, `telegram` или `litellm`. Клиентам нужен запущенный backend, бэкенду — LiteLLM, шлюзу — локальная Ollama.

```sh
# Запуск
docker compose up --build -d backend

# Пересборка и перезапуск
docker compose up --build --force-recreate --no-deps -d backend
```

## Остановка

```sh
docker compose --profile telegram --profile observability down
```

## Скиллы и локальные инструменты

Скиллы обнаруживаются при запуске из `agent-core/src/main/resources/skills/<id>/SKILL.md`.
Добавьте файл, затем пересоберите backend:

```markdown
---
name: my-skill
description: Когда использовать этот скилл и какую задачу он решает.
---

Инструкция для модели.
```

`name` должен совпадать с именем папки (строчные латинские буквы, цифры, дефисы).
Краткий каталог автоматически добавляется к системному промпту в каждом запросе.
Полную инструкцию модель получает через `load_skill(id)`. Пример — `study-quiz`:
отправьте материал в чат и попросите провести по нему опрос.

Для нового локального тулза добавьте класс в пакет `burmalda` или его подпакет:

```java
@Component
public class EchoTool implements AgentTool<EchoTool.Params> {
    public record Params(@ToolParam(description = "Текст для возврата") String text) {}

    public String name() { return "echo"; }
    public String description() { return "Вернуть переданный текст"; }
    public Class<Params> parametersType() { return Params.class; }
    public String execute(Params params) { return params.text(); }
}
```

Импорты: `burmalda.tools.AgentTool`, `burmalda.tools.ToolParam`,
`org.springframework.stereotype.Component`. Регистрация автоматическая; список тулзов
и агентский цикл менять не нужно. Зависимости можно передавать через конструктор,
как в `LoadSkillTool`.

Параметры — Java record с `@ToolParam` на каждом поле. Поддерживаются `String`,
`boolean`, `int`, `long`, `double`, их обёртки, enum и вложенные record.
Для необязательного поля используйте `required = false` и ссылочный тип;
параметр нужно пропустить, явный `null` не принимается. Списки и произвольные Map
пока не поддерживаются. Некорректные схемы и дубли имён останавливают запуск.

Ядро проверяет аргументы, выполняет вызовы последовательно и возвращает результаты
или ошибки модели. По умолчанию разрешены 8 раундов вызовов и до 16 тулзов за раунд;
настройки — `AGENT_MAX_TOOL_ROUNDS` и `AGENT_MAX_CALLS_PER_ROUND` в `.env`.
Операции ввода-вывода внутри новых тулзов должны иметь собственные таймауты.
Ядро загружает список инструментов из `GET /tools` сервиса MCP перед каждым ходом
и делегирует вызовы через `POST /tools/call`. При недоступности каталога чат
продолжает работать со встроенными инструментами. Для запуска ядра вне Docker
задайте `MCP_SERVICE_URL=http://localhost:8081` при стандартном порте сервиса.

Контекст модели сохраняет вызовы и результаты инструментов между сообщениями.
Клиенты получают только сообщения пользователя и итоговые ответы. При ошибке всего
хода его история не сохраняется; выполненные внешние действия не откатываются,
поэтому тулзы с побочными эффектами должны учитывать возможный повтор запроса.

## Наблюдаемость

Установите `OBSERVABILITY_ENABLED=true` в `.env`, затем запустите:

```sh
docker compose --profile observability up --build -d
# Вместе с Telegram:
docker compose --profile observability --profile telegram up --build -d
```

Откройте http://localhost:6006 → проект `burmalda`. После сообщения в чат появится
трассировка `agent.turn`: запросы к шлюзу `llm.chat` и исполнения `tool.<имя>`.
По `session.id` можно найти все ходы одного чата. Экспорт идёт в фоне, поэтому
завершённые операции появляются с небольшой задержкой.

Расход токенов за период виден в **Dashboards** → `burmalda` → **Token usage**.
График показывает входные и выходные токены из `usage` ответа LiteLLM.
Откройте `llm.chat`, чтобы посмотреть расход одного вызова, `agent.turn` — чтобы
увидеть сумму по вызовам модели за одно сообщение, или **Sessions** — расход по чату.
Агрегаты используют новые трейсы с заполненным `usage`.

В атрибуте `llm.cost.total` хранится стоимость API-вызова в USD из заголовка
`x-litellm-response-cost`. Для локальной Ollama при отсутствии цены от шлюза
записывается `0`. График **Cost** в Phoenix использует оценку по его каталогу цен.

В трассировке сохраняются тексты пользователя, системный промпт, история, схемы
инструментов, загруженные скиллы, аргументы/результаты тулзов, JSON ответов шлюза
и `reasoning_content`, если оно пришло. Вызовы связаны через `tool_call.id`.
Видны длительность, HTTP-статус, ошибки тулзов и всего хода. Reasoning не попадает
в историю клиентов. Заголовки авторизации не записываются.

Phoenix доступен только на localhost, без входа; содержимое диалогов хранится
в Docker volume `phoenix-data` и сохраняется после перезапуска. `down -v` удалит его.
Ограничение на одно текстовое поле — `OBSERVABILITY_MAX_CONTENT_CHARS` (262144
символа по умолчанию); обрезка отмечается атрибутами `.truncated` и `.original_length`.
JSON в обрезанном поле может быть неполным. При большом числе сообщений/тулзов
структурированные атрибуты ограничены 2048 на span; полное тело хранится отдельно
в `input.value` / `output.value` с указанным ограничением длины.

Для отключения установите `OBSERVABILITY_ENABLED=false` и пересоздайте backend:

```sh
docker compose up --build --force-recreate --no-deps -d backend
docker compose --profile observability stop phoenix
```

## Дополнения в .env  
Зайди в Google Cloud Console https://console.cloud.google.com/?spm=a2ty_o01.29997173.0.0.789cc921FuYptF
Создай новый проект (или выбери существующий)  
Включи API:  
Google Calendar API  
Google Sheets API  
Перейди в Credentials -> Create Credentials -> OAuth client ID  
Тип приложения: Desktop app  
Скопируй Client ID и Client Secret в .env  

В https://console.cloud.google.com/apis/credentials/consent
Audience -> Add Test User

Получить refresh token  
`curl -X POST https://oauth2.googleapis.com/token \
  -d client_id=YOUR_CLIENT_ID \
  -d client_secret=YOUR_CLIENT_SECRET \
  -d code=AUTHORIZATION_CODE \
  -d grant_type=authorization_code \
  -d redirect_uri=urn:ietf:wg:oauth:2.0:oob`  
```sh
$body = @{
client_id     = "YOUR_CLIENT_ID"
client_secret = "YOUR_CLIENT_SECRET"
code          = "AUTHORIZATION_CODE"
grant_type    = "authorization_code"
redirect_uri  = "urn:ietf:wg:oauth:2.0:oob"
}

Invoke-RestMethod -Uri "https://oauth2.googleapis.com/token" `
                  -Method Post `
-Body $body
```

Authorization id получать в https://accounts.google.com/o/oauth2/v2/auth?client_id=CLIENT_ID&redirect_uri=urn:ietf:wg:oauth:2.0:oob&response_type=code&scope=https://www.googleapis.com/auth/calendar%20https://www.googleapis.com/auth/spreadsheets&access_type=offline&prompt=consent


Из корня проекта  
`git clone https://github.com/Raleose/ozon-customer-mcp.git ./ozon-customer-mcp`  
  
Собрать образ  
```sh
cd ./ozon-customer-mcp  
docker build -t ozon-customer-mcp:latest .  
cd ..  
```