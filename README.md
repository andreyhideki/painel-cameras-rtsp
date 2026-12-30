# Painel Câmeras RTSP

App Android, escrito em **Java**, que exibe até 4 câmeras RTSP ao vivo na tela de um tablet.

A finalidade é aproveitar dispositivos com hardware antigo, que os apps atuais já não atendem, como
painel de monitoramento. Foi desenvolvido e testado num deles: o Galaxy Tab 3 7.0 (SM-T210) com Android 4.4.
Por isso é leve e **não usa bibliotecas externas**, só os recursos nativos do Android, incluindo o player de vídeo.
Funciona no **Android 4.4 (API 19) ou mais novo**.

## Funções

**Câmeras e layout**
- Até **4 câmeras**: cada campo de URL preenchido na configuração é uma câmera.
- Layouts: **tela cheia** (uma câmera por vez) ou **grade com 2, 3 ou 4 câmeras**
  (2 = lado a lado, 3 = duas em cima e uma centralizada, 4 = 2 × 2).
- Se houver mais câmeras do que o layout comporta, elas são divididas em **páginas**.

**Informações na tela**
- **Resolução e qualidade** de cada câmera ao lado do nome, ex.: `Câmera 1 · 1280×720 (HD)`.
- **Bateria do aparelho** (canto inferior direito): percentual e se está carregando, carregada ou fora do carregador.
- **Versão instalada:** no topo da tela **⚙ Configurar**, para comparar com a aba *Releases* do repositório.

**Gestos no painel**
| Gesto | Ação |
|---|---|
| Deslizar para a esquerda / direita | Próxima / anterior câmera (tela cheia) ou página (grade) |
| Deslizar para cima / baixo na metade **esquerda** | Brilho da tela (fica salvo) |
| Deslizar para cima / baixo na metade **direita** | Volume de mídia (áudio das câmeras) |
| Toque numa câmera (grade) | Amplia para tela cheia; toque de novo volta à grade |
| Toque numa câmera parada | Tenta conectar de novo |
| Toque longo ou botão **⚙ Configurar** | Abre a configuração |

**Troca automática:** opcionalmente troca de câmera/página sozinho a cada 10, 20, 30 ou 60 s.

**Conexão**
- **Proxy RTSP interno** com autenticação Digest correta. O player nativo do Android 4.4
  calcula o Digest com um realm fixo ("Streaming Server") e falha com câmeras TP-Link/Tapo;
  o proxy faz o login no lugar dele. Câmeras que só aceitam Basic são recusadas (ver *Segurança*).
- **No máximo 3 tentativas seguidas por câmera** (intervalos de 5 s e 10 s). Depois disso a câmera
  fica parada até um toque nela ou até salvar a configuração — evita que a câmera bloqueie o RTSP
  por excesso de logins errados (as Tapo bloqueiam por alguns minutos).
- Tela sempre ligada, tela cheia imersiva e abertura automática ao ligar o aparelho.

## Decisões técnicas

**Por que Java, e não Rust ou outra linguagem nativa?**
- **O APK já é mínimo:** cerca de 33 KB. Só a biblioteca padrão do Rust costuma acrescentar centenas de KB.
- **O trabalho pesado não está no Java:** quem recebe e decodifica o vídeo é o player do Android
  (`VideoView`/`MediaPlayer`), que já é código nativo. O Java cuida da tela, dos gestos e do proxy RTSP.
- **O Java continuaria necessário:** tela, configuração e abertura ao ligar dependem das APIs do Android,
  então o projeto passaria a ter duas linguagens.
- **Compatibilidade:** as versões recentes do Rust e do NDK exigem API 21 ou mais; o Android 4.4 é API 19.

**Por que um script de build, e não Gradle?**
- O `build.ps1` chama direto as ferramentas do Android SDK e do JDK para compilar, empacotar, alinhar e
  assinar o APK. Sem bibliotecas externas para gerenciar, o Gradle só traria mais arquivos e downloads,
  sem ganho no app.
- O script é **necessário para gerar o APK**, tanto no PC quanto no GitHub Actions, mas não vai dentro dele.
- Em contrapartida, o projeto não abre direto no Android Studio como um projeto Gradle.

## Estrutura do projeto

```
painel-cameras-rtsp/
├─ build.ps1                  # script de build (sem Gradle)
├─ README.md
├─ LICENSE                    # licença MIT
├─ .env.example               # modelo do .env (senha da chave)
├─ .github/workflows/
│  └─ build-apk.yml           # GitHub Actions: gera o APK a cada PR mergeado na main
├─ src/
│  ├─ AndroidManifest.xml
│  └─ java/br/homelab/painelrtsp/
│     ├─ MainActivity.java    # painel: layouts, páginas, gestos, reconexão
│     ├─ SettingsActivity.java# tela de configuração
│     ├─ RtspProxy.java       # proxy RTSP local com autenticação
│     ├─ Config.java          # preferências salvas
│     ├─ ConfigReceiver.java  # configuração pelo ADB (protegida)
│     └─ BootReceiver.java    # abre o painel ao ligar
├─ keystore/
│  └─ painel.keystore         # chave de assinatura (guarde!)
├─ dist/                      # APK gerado (PainelCameras.apk)
└─ build/                     # arquivos temporários do build (pode apagar)
```

## Requisitos para compilar (Windows)

- **Android SDK** com `build-tools` e ao menos uma plataforma (`platforms\android-XX`).
  O script usa a versão mais nova de cada. Caminho padrão `C:\Android\Sdk`
  (ou a variável `ANDROID_HOME` / o parâmetro `-Sdk`).
- **JDK 17+** no PATH (`javac`, `keytool`).
- **PowerShell 7** (`pwsh`). Não precisa de Gradle nem Android Studio.

## Gerar o APK

```powershell
pwsh -File build.ps1                       # gera dist\PainelCameras.apk
pwsh -File build.ps1 -Install              # gera, instala via ADB e abre o painel
pwsh -File build.ps1 -Sdk D:\Android\Sdk   # outro caminho do SDK
pwsh -File build.ps1 -VersionName 1.1 -VersionCode 2
```

O script compila, assina e **verifica a assinatura** do APK. Ao final mostra o caminho e o tamanho.

### Instalar em outros aparelhos

- **Com PC:** ative a *Depuração USB* no aparelho e rode `build.ps1 -Install`
  (ou `adb install -r dist\PainelCameras.apk`).
- **Sem PC:** copie `dist\PainelCameras.apk` para o aparelho e abra o arquivo
  (permita *Fontes desconhecidas* em Configurações → Segurança).
- Em aparelhos com Google Play pode aparecer o aviso **"Verificar apps"** na instalação; basta responder.

## Assinatura (keystore)

O APK é assinado com `keystore\painel.keystore` (alias `painel`). A senha fica no
arquivo `.env`, na raiz do projeto, que não vai para o repositório. Use o `.env.example` como modelo:

```
PAINEL_KEYSTORE_PASSWORD=senha-da-sua-chave
```

**A pasta `keystore/` não vai para o repositório** (está no `.gitignore`), porque quem tiver
a chave consegue assinar atualizações que os aparelhos aceitam. **Guarde uma cópia dela em local
seguro** (fora do Git): para *atualizar* o app num aparelho que já o tem, o novo APK precisa
da mesma chave.

Num clone novo (sem a chave), o `build.ps1` cria uma chave nova automaticamente, com senha aleatória salva no `.env`. O APK funciona,
mas para instalar em aparelhos que já têm o app assinado com a chave antiga é preciso
**desinstalar** o app antes (a configuração das câmeras será perdida). Para manter a mesma chave,
copie o `painel.keystore` guardado para `keystore\` e o `.env` para a raiz antes de rodar o build.

A senha e o alias também podem vir das variáveis de ambiente `PAINEL_KEYSTORE_PASSWORD`
e `PAINEL_KEY_ALIAS` (usadas no GitHub Actions).

## Build automático (GitHub Actions)

O workflow [`.github/workflows/build-apk.yml`](.github/workflows/build-apk.yml) gera o APK
**sempre que um Pull Request é mergeado na branch `main`** (PR fechado sem merge não dispara).
Também dá para rodar manualmente em **Actions → Build APK → Run workflow**.

Cada execução:
1. compila no runner Windows com o Android SDK e o JDK 17;
2. numera a versão como `1.0.<número da execução>` (o `versionCode` cresce a cada build);
3. publica o APK como **artefato** da execução e cria uma **Release** `v1.0.N` com o
   `PainelCameras-1.0.N.apk` anexado (aba *Releases* do repositório).

### Configurar a chave de assinatura (uma vez)

Sem a chave, o Actions assina com uma chave nova a cada build (aparece um aviso) e o APK
**não atualiza** o app já instalado. Para usar a mesma chave do PC:

1. Copie o keystore em Base64 para a área de transferência:
   ```powershell
   [Convert]::ToBase64String([IO.File]::ReadAllBytes("keystore\painel.keystore")) | Set-Clipboard
   ```
2. No GitHub: **Settings → Secrets and variables → Actions → New repository secret**
   - `PAINEL_KEYSTORE_BASE64` = conteúdo copiado
   - `PAINEL_KEYSTORE_PASSWORD` = senha da chave
   - (opcional) `PAINEL_KEY_ALIAS`, se for diferente de `painel`.

### Versões locais x Actions

O Android não aceita instalar uma versão com `versionCode` **menor** que a instalada.
Se o tablet já tiver um APK do Actions (ex.: `1.0.7`), gere os builds locais com um código maior:
`pwsh -File build.ps1 -VersionName 1.0.8-local -VersionCode 8` — ou desinstale antes.

## Configuração das câmeras

No painel, toque em **⚙ Configurar**:
1. **Câmeras:** preencha de 1 a 4 URLs. Formato: `rtsp://usuario:senha@IP:554/caminho`.
2. **Layout:** tela cheia ou grade de 2, 3 ou 4.
3. **Troca de câmera / página:** só manual ou automática.
4. **Salvar** — também zera o contador de tentativas das câmeras.

Também dá para configurar pelo ADB (só o ADB consegue; outros apps instalados não):

```powershell
adb shell am broadcast -n br.homelab.painelrtsp/.ConfigReceiver `
  --ei layout 2 --ei rotate 0 `
  --es url1 "rtsp://usuario:senha@192.0.2.10:554/stream2" `
  --es url2 "rtsp://usuario:senha@192.0.2.11:554/stream2"
```

### Câmeras TP-Link / Tapo

- URL: `rtsp://usuario:senha@IP:554/stream2` (`stream1` = alta resolução, `stream2` = substream).
- O usuário/senha **não** é a conta TP-Link: é a **Conta da câmera** criada no app Tapo em
  *Câmera → Configurações → Configurações avançadas → Conta da câmera* (cada câmera tem a sua).
  A senha não pode ser consultada, só redefinida.
- O IP aparece em *Configurações → Informações do dispositivo*. Reserve o IP no roteador
  (DHCP estático) para ele não mudar.
- **Teste a URL no VLC do PC antes** de colocar no tablet: senha errada repetida bloqueia o RTSP
  da câmera por alguns minutos.

## Dicas e limitações

- Use o **substream** (H.264, até 720p). H.265 não é suportado pelo Android 4.4,
  e várias câmeras em alta resolução podem travar um tablet fraco.
- Com mais de uma câmera na tela, o áudio de todas toca junto; para silenciar,
  deslize para baixo na metade direita até "Mudo".
- A troca de página reconecta as câmeras exibidas (1–2 s por câmera).
- Só URLs `rtsp://` são aceitas.

## Segurança

**No app**
- Configuração pelo ADB só pelo `ConfigReceiver`, protegido pela permissão `android.permission.DUMP`
  (que só o shell do ADB e o sistema têm): outros apps do aparelho não trocam as URLs das câmeras.
- O proxy usa **só autenticação Digest**. Basic (senha praticamente em texto) é recusada,
  mesmo que a câmera — ou alguém se passando por ela na rede — ofereça só Basic.
- O proxy local (`127.0.0.1`) exige um **token aleatório** na URL: outros apps não assistem às câmeras.
  A câmera só é contatada depois que o token é validado, com prazo de 5 s e limite de conexões à espera.
- Limites de tamanho nas mensagens RTSP: uma resposta maliciosa não derruba o app por falta de memória.
- Só `rtsp://`: URLs `http://` passariam pelos leitores de mídia vulneráveis do Android 4.4 (Stagefright).
- As senhas salvas **nunca são exibidas** na tela de configuração (aparecem como `••••••`). Ao mudar o
  usuário ou o endereço de uma câmera, é preciso digitar a senha de novo. Elas continuam
  guardadas sem criptografia nas preferências privadas do app (`allowBackup=false`).
- O painel aparece por cima da tela de bloqueio (por design): quem estiver com o tablet vê as câmeras.

**No aparelho (Android 4.4, sem atualizações desde 2014)**

O sistema tem falhas conhecidas que o app não consegue corrigir, por exemplo Stagefright
(CVE-2015-1538 e outras), BlueBorne (CVE-2017-0781/0782/0785), KRACK (CVE-2017-13077…13088)
e Dirty COW (CVE-2016-5195). Para reduzir o risco:
- **desligue o Bluetooth** do tablet;
- não instale outros apps nem use o navegador nele;
- se possível, deixe tablet e câmeras numa rede separada (VLAN / Wi-Fi de convidados) sem internet;
- use senhas fortes nas contas das câmeras e mantenha o firmware delas atualizado
  (ex.: Tapo C200 teve a CVE-2021-4045, execução de código sem login).

## Diagnóstico

```powershell
adb logcat -s PainelRtspProxy:* MyHandler:* ARTSPConnection:*
```

- `câmera recusou usuário/senha (401)` → usuário/senha errados na URL.
- `câmera não ofereceu autenticação Digest` → a câmera só aceita Basic (recusado por segurança).
- `ECONNREFUSED` ou nenhuma resposta → câmera fora do ar ou com o RTSP bloqueado temporariamente
  (aguarde alguns minutos ou reinicie a câmera).

## Licença

Distribuído sob a [licença MIT](LICENSE): uso, modificação e redistribuição livres, inclusive comerciais,
mantendo o aviso de copyright. O software é fornecido sem garantias.
