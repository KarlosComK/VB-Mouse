# VB Mouse

Remove o limite de borda da câmera do Roblox no mobilador Android (mouse/teclado via OTG ou Bluetooth).
Injeta eventos `MotionEvent` com `SOURCE_TOUCHSCREEN` + `TOOL_TYPE_FINGER`, fazendo o jogo interpretar o movimento como arrasto de dedo, não como cursor.

## Build

Sem Android Studio local — basta abrir o repositório no GitHub e baixar o artifact do workflow
`.github/workflows/build.yml` (JDK 17 Temurin + Gradle 8.9 + `gradle assembleDebug`).

Localmente, com JDK 17 e Android SDK 35 instalados:

```powershell
gradle assembleDebug
```

APK: `app/build/outputs/apk/debug/app-debug.apk`

## Uso

1. Escolha **Shizuku** ou **Root**.
2. Conceda "Mostrar sobre outros apps" (sobreposição).
3. Toque em **Autorizar**:
   - Shizuku: concede a permissão do app no gerenciador Shizuku.
   - Root: o popup do Magisk/KernelSU/APatch aparece. No KernelSU/APatch, se não aparecer, autorize o VB Mouse manualmente no gerenciador.
4. Ajuste a sensibilidade (0.1x – 5.0x, padrão 1.5x) e toque em **Iniciar**.
5. Use o botão discreto no topo, **Alt esquerdo** ou **Esc** para ativar/desativar o modo câmera.
6. Com a câmera ativa, **segure o botão direito do mouse** para girar: quando o cursor virtual chega perto da borda, o arrasto é reiniciado no centro, permitindo giros contínuos de 360°. O **botão esquerdo** é reencaminhado ao Roblox normalmente.

> No Roblox em modo mouse/teclado (cursor visível, sem joystick na tela), o jogo usa eventos de mouse, não toques. O `requestPointerCapture()` falha nesse cenário sem roubar o foco (e, com foco, quebra o WASD). O MouseBridge lê o mouse real em `/dev/input/event*`, desativa o dispositivo físico e envia os deltas para um **mouse HID virtual criado em `/dev/uhid`**. O Roblox vê um mouse de verdade com eixos relativos, então a câmera continua girando quando o cursor chega à borda. Requer permissão para `/dev/uhid` (Root; no Shizuku o UID shell pode não conseguir). O mouse físico é restaurado ao parar.

## Arquitetura

| Arquivo | Função |
|---|---|
| `IInputInjector.aidl` | IPC Binder: `injectTouch(action, x, y)` e `destroy()` |
| `InputInjectorService.kt` | Shizuku user service (processo `:input`, identidade shell/root) |
| `RootInjectorServer.kt` | Entry point `main()` executado por `app_process` via `Shell.cmd` da libsu |
| `InjectorClient.kt` | Cliente Binder (Shizuku) e cliente `LocalSocket` 12 bytes (Root) |
| `TouchInjector.kt` | Reflexão em `InputManager.injectInputEvent` com modo assíncrono `0` |
| `VirtualMouse.kt` | Cria um mouse HID real via `/dev/uhid` (relatório de 3 botões + eixos relativos) |
| `MouseBridge.kt` | Lê o mouse em `/dev/input/event*`, desativa o dispositivo físico e repassa os deltas ao mouse virtual |
| `OverlayService.kt` | Overlay com botão discreto; envia `CTRL_SCREEN/START/STOP` ao processo privilegiado |

### IPC Root

O processo root escuta em um `LocalServerSocket` no namespace abstract (`vb_mouse_injector`)
e, como fallback, em um socket de arquivo em `cacheDir/injector.sock`. Cada pacote tem 12 bytes:
`[action: Int][x: Float][y: Float]`.

Comando executado (o nome da classe usa o pacote real do app — o enunciado mencionava
`com.mobilador.freemouse`, ajustado aqui para `com.vibecode.mouse`):

```sh
CLASSPATH=<apkPath> app_process /system/bin com.vibecode.mouse.RootInjectorServer <socketPath>
```

## Limitações

- A injeção depende de `InputManager.injectInputEvent` (API oculta). Ela funciona nos processos
  privilegiados (Shizuku/root), onde não há restrição de non-SDK APIs.
- O toggle por teclado (Alt/Esc) só funciona enquanto a janela de captura está focada (câmera presa);
  no modo cursor livre, use o botão flutuante.
