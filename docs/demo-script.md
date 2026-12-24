# Demo video script (≤ 3 min, recorded on a Seeker)

> **Outdated (2026-12-24).** This is the script of the published 0.1.0 demo. Its statements about time left "before
> rewards are paid" are wrong: a commission raise in epoch N first applies to the rewards of epoch N+2. See
> "Known errors in 0.2.1" in the README.

**Before recording:** allow notifications once off-camera; copy the validator address
`5AC692spnjbegP7ttCXJEzUe8S81sLYsqJd8Ae6Zv1xU`; record the screen (Quick Settings → Screen record).
Checks take ~30 s on the free public RPC: keep the loading steps for 3–4 s and cut the rest. Never fake a result.

| # | Time | Do | Say (English) |
|---|---|---|---|
| 1 | 0:00–0:15 | Home screen, hold | "Wallets show a validator's commission as it is right now. One validator raises it to 100% about 13 hours before every epoch ends and drops it back to zero minutes after rewards are paid. Wallets show zero percent. Its delegators get nothing." |
| 2 | 0:15–0:55 | Paste the validator address → **Check** → open validator details, scroll the commission history | "I paste that validator's address. Stake Health reads the chain straight from the phone, no server. It finds the validator's withdraw authority and its commission changes. Right now it has raised its commission to 100% in the current epoch, and this is the twelfth time: raise before the boundary, lower right after. Every row links to the transaction on Solscan." (tap one link, 2 s, back) |
| 3 | 0:55–1:30 | Back → **Connect wallet** → approve in Seed Vault → report loads | "Now my own wallet, through Mobile Wallet Adapter and Seed Vault. Each stake account gets a health score with plain-language reasons. Values are in dollars using CoinGecko prices, and if a validator took my rewards the app estimates how much I lost in SOL and dollars." |
| 4 | 1:30–1:55 | **Sign to verify this wallet** → approve → "Verified ✓" | "To enable alerts I prove the wallet is mine: the wallet signs a plain message, not a transaction, and the phone verifies the Ed25519 signature on the device." |
| 5 | 1:55–2:25 | Tap **Unstake (deactivate)** on a stake card → show the review screen → **back, do not sign** | "If a validator misbehaves I can leave it in one tap. The app builds the Stake program transaction, simulates it on mainnet and explains exactly what will be signed before the wallet opens. I'll cancel here." |
| 6 | 2:25–2:45 | Epoch card → switch **Watch this wallet** on | "Watching runs an hourly background check and sends a local notification when a validator goes offline, raises commission or starts a rug — hours before rewards are paid. The epoch card counts healthy epochs in a row." |
| 7 | 2:45–3:00 | Settings → credits line | "Bring your own RPC for speed. Price data by CoinGecko, pool data by GeckoTerminal. No keys, no server, open source. Stake Health: know if your stake is really earning." |

## Перевод текста (для себя)

1. «Кошельки показывают комиссию валидатора такой, какая она сейчас. Один валидатор поднимает её до 100% примерно за 13 часов до конца каждой эпохи и возвращает к нулю через минуты после выплаты наград. Кошельки показывают ноль процентов. Его делегаторы не получают ничего.»
2. «Вставляю адрес этого валидатора. Stake Health читает блокчейн прямо с телефона, без сервера. Находит ключ, управляющий валидатором, и все изменения комиссии. Прямо сейчас он поднял комиссию до 100% в текущей эпохе, и это уже двенадцатый раз: поднять перед границей, опустить сразу после. Каждая строка — ссылка на транзакцию в Solscan.»
3. «Теперь мой кошелёк, через Mobile Wallet Adapter и Seed Vault. Каждый стейк-аккаунт получает оценку с понятными причинами. Суммы в долларах по ценам CoinGecko, а если валидатор забрал награды, приложение оценивает потерю в SOL и долларах.»
4. «Чтобы включить уведомления, подтверждаю, что кошелёк мой: подписывается простое сообщение, не транзакция, и телефон сам проверяет подпись.»
5. «Если валидатор ведёт себя плохо, можно уйти одним нажатием. Приложение собирает транзакцию, симулирует её в сети и объясняет, что именно будет подписано. Здесь я отменю.»
6. «Слежение раз в час проверяет сеть в фоне и присылает уведомление, если валидатор отключился, поднял комиссию или начал рагпул — за часы до выплаты. Карточка эпохи считает здоровые эпохи подряд.»
7. «Свой RPC — для скорости. Цены — CoinGecko, пулы — GeckoTerminal. Без ключей, без сервера, открытый код. Stake Health: знайте, приносит ли ваш стейк доход.»
