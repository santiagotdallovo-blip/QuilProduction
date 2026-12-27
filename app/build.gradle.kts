import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("com.google.devtools.ksp")
}

android {
    namespace = "com.santiovox.quilproduction"
    // 37.2: exigido pelo GeckoView e pelo Jetpack atual. O targetSdk continua 36 (comportamento de execução igual).
    compileSdk {
        version = release(37) { minorApiLevel = 2 }
    }
    ndkVersion = "29.0.14206865"

    defaultConfig {
        // Um APK universal: as quatro arquiteturas vão juntas e o Android instala só a do aparelho.
        externalNativeBuild {
            cmake {
                abiFilters.addAll(listOf("arm64-v8a", "armeabi-v7a", "x86_64", "x86"))
                arguments.addAll(
                    listOf(
                        "-DCMAKE_BUILD_TYPE=Release", "-DBUILD_SHARED_LIBS=ON", "-DANDROID_STL=c++_shared",
                        // uma biblioteca por geração de processador; a certa é escolhida em tempo de execução
                        "-DGGML_BACKEND_DL=ON", "-DGGML_CPU_ALL_VARIANTS=ON", "-DGGML_NATIVE=OFF", "-DGGML_LLAMAFILE=OFF",
                        "-DGGML_OPENMP=OFF", "-DGGML_CPU_KLEIDIAI=OFF", "-DLLAMA_BUILD_COMMON=OFF", "-DLLAMA_BUILD_TESTS=OFF",
                        "-DLLAMA_BUILD_TOOLS=OFF", "-DLLAMA_BUILD_EXAMPLES=OFF", "-DLLAMA_BUILD_SERVER=OFF", "-DLLAMA_BUILD_APP=OFF",
                        "-DLLAMA_OPENSSL=OFF", "-DLLAMA_BUILD_IS_DEV=OFF",
                    ),
                )
            }
        }

        applicationId = "com.santiovox.quilproduction"
        minSdk = 26
        targetSdk = 36
        versionCode = 65
        versionName = "4.13.0"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.31.6"
        }
    }

    // Bibliotecas nativas comprimidas no APK (ONNX, Tesseract, WireGuard, ARCore): download menor na instalação direta.
    packaging {
        jniLibs {
            // x86_64 só existe em emuladores e aparelhos antigos: bastam as variantes até Haswell (economiza ~15 MB).
            excludes += listOf("alderlake", "cannonlake", "cascadelake", "cooperlake", "icelake", "piledriver", "sapphirerapids", "skylakex", "zen4")
                .map { "lib/x86_64/libggml-cpu-$it.so" }
            // ferramentas de linha de comando do WireGuard (GPL-2.0) que só servem com root: o Quil usa o wireguard-go
            excludes += listOf("**/libwg.so", "**/libwg-quick.so")
            pickFirsts += "**/libc++_shared.so"
            // a biblioteca padrão do Python é um ZIP com nome de biblioteca: não é ELF, não há o que remover
            keepDebugSymbols += "**/libquilpystd.so"
            // Node 26 e as bibliotecas dele (Alpine, ELF já sem símbolos e com nomes trocados por tools/node/preparar.py: libn*.so) e o
            // boot (é JavaScript): vão como estão, sem passar pelo strip
            keepDebugSymbols += listOf(
                "libquilnode", "libquilnodeboot", "libn*",
                // proot do Linux nativo (tools/linux-base/construir_proot.py): já sem símbolos; o carregador não aceita o strip do AGP
                "libquilproot", "libquilprootloader", "libquilprootloader32",
            ).map { "**/$it.so" }
            useLegacyPackaging = true
        }
    }

    // CPython nativo (64 bits), gerado por tools/python/preparar.py a partir dos pacotes oficiais de python.org.
    sourceSets["main"].jniLibs.srcDir("src/main/jniLibsPython")
    // Node.js 26 LTS nativo (64 bits), gerado por tools/node/preparar.py a partir dos pacotes da Alpine (com a libc dela).
    sourceSets["main"].jniLibs.srcDir("src/main/jniLibsNode")
    // Linux do Quil (4 arquiteturas): o proot compilado de native/proot e, como asset, a raiz da Alpine com o nosso repositório
    // (tools/linux-base). Num build de uma arquitetura só (Android Studio, testes), só o pacote dela entra.
    sourceSets["main"].jniLibs.srcDir("src/main/jniLibsBase")
    val oneAbi = providers.gradleProperty("android.injected.build.abi").orNull?.substringBefore(',')
    for (abi in listOf("arm64-v8a", "armeabi-v7a", "x86_64", "x86")) if (oneAbi == null || oneAbi == abi) sourceSets["main"].assets.srcDir("src/main/linuxBase/$abi")
    // Arquivos compactados (libarchive) e fala offline (eSpeak NG): fontes em native/, gerados por tools/quilkit/construir.py.
    sourceSets["main"].jniLibs.srcDir("src/main/jniLibsKit")
    // Os exemplos da V4 vão no APK de TESTE (não no do Quil): ExamplesTest instala e abre cada um de verdade.
    sourceSets["androidTest"].assets.srcDir("../exemplos/v4")
    // módulos wasm de teste do Nexus (fontes C em src/androidTest/wasm, compilados com o clang do NDK --target=wasm32)
    sourceSets["androidTest"].assets.srcDir("src/androidTest/assets-nexus")
    // os 25 apps de referência da V5 (RefAppsTest): só no APK de teste
    sourceSets["androidTest"].assets.srcDir("../exemplos/referencia-v5")
    // os exemplos da skill são provados no aparelho como vão para o usuário
    sourceSets["androidTest"].assets.srcDir("../skill/quil-app-builder/examples")
    // os esquemas que o Room exportou a cada versão: LibraryTest monta bancos antigos de verdade e atualiza (só no APK de teste)
    sourceSets["androidTest"].assets.srcDir("schemas")
    // o bootstrap que a 4.12 instalava: LinuxBaseTest monta um ambiente antigo de verdade para provar a passagem (só no APK de teste do emulador)
    if (oneAbi == "x86_64") sourceSets["androidTest"].assets.srcDir("src/main/jniLibsTermux/x86_64")

    // O disco do Linux já vai comprimido bloco a bloco: sem compressão no APK, o Quil lê direto no deslocamento.
    androidResources {
        noCompress += "pack"
        noCompress += "tar" // o pacote do Linux já é de arquivos comprimidos
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    // Assinatura do release: lê keystore.properties (fora do controle de versão).
    // Sem esse arquivo, o release sai sem assinatura em vez de quebrar o build.
    val keystoreProps = Properties().apply {
        val f = rootProject.file("keystore.properties")
        if (f.exists()) f.inputStream().use { load(it) }
    }
    val hasReleaseKey = keystoreProps.getProperty("storeFile") != null

    signingConfigs {
        if (hasReleaseKey) {
            create("release") {
                storeFile = rootProject.file(keystoreProps.getProperty("storeFile"))
                storePassword = keystoreProps.getProperty("storePassword")
                keyAlias = keystoreProps.getProperty("keyAlias")
                keyPassword = keystoreProps.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        // Debug instala ao LADO do release (outro applicationId): dá para testar atualização sobre o app real sem desinstalar.
        debug {
            applicationIdSuffix = ".debug"
            versionNameSuffix = "-debug"
        }
        release {
            isMinifyEnabled = false
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            if (hasReleaseKey) signingConfig = signingConfigs.getByName("release")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

ksp {
    arg("room.schemaLocation", "$projectDir/schemas")
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2026.12.00")
    implementation(composeBom)
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-core")
    implementation("androidx.compose.ui:ui-tooling-preview")
    debugImplementation("androidx.compose.ui:ui-tooling")

    implementation("androidx.core:core-ktx:1.20.0")
    implementation("androidx.activity:activity-compose:1.13.1")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.11.1")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.11.1")
    implementation("androidx.navigation:navigation-compose:2.10.2")

    implementation("androidx.room:room-runtime:2.8.5")
    implementation("androidx.room:room-ktx:2.8.5")
    ksp("androidx.room:room-compiler:2.8.5")

    implementation("androidx.webkit:webkit:1.18.0")
    // V5 §32: OAuth pelo navegador do sistema (Custom Tabs) e contas Google pelo Play services (AuthorizationClient)
    implementation("androidx.browser:browser:1.8.0")
    implementation("com.google.android.gms:play-services-auth:21.3.0")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    // Descrições de API em YAML (OpenAPI) no agente: só o leitor, sem criar objetos Java. Apache-2.0.
    implementation("org.snakeyaml:snakeyaml-engine:2.9")

    // Segundo motor de navegação (Mozilla Gecko), escolhido por app em Detalhes: ARM64, ARMv7 e x86_64.
    implementation("org.mozilla.geckoview:geckoview-omni:162.0.20261218144139")

    // JavaScript e WebAssembly sem tela, num processo isolado do WebView (Quil.wasm / scripts agendados).
    implementation("androidx.javascriptengine:javascriptengine:1.1.1")
    // Câmera nativa (Quil.camera) e leitura de códigos (ZXing, só Java).
    implementation("androidx.camera:camera-camera2:1.5.1")
    implementation("androidx.camera:camera-lifecycle:1.5.1")
    implementation("androidx.camera:camera-view:1.5.1")
    implementation("androidx.camera:camera-video:1.5.1")
    implementation("com.google.zxing:core:3.5.4")
    // OCR no aparelho (Tesseract, sem enviar nada).
    implementation("cz.adaptech.tesseract4android:tesseract4android:4.9.0")
    // Inferência de modelos .onnx num processo isolado (Quil.models).
    implementation("com.microsoft.onnxruntime:onnxruntime-android:1.32.0")
    // VPN WireGuard (Quil.vpn) e realidade aumentada (Quil.ar).
    implementation("com.wireguard.android:tunnel:1.0.20260102")
    implementation("com.google.ar:core:1.57.0")
    // Banco de dados cifrado (Quil.sql.open com encrypted). Sem dependências transitivas: usa o androidx.sqlite do Room.
    implementation("net.zetetic:sqlcipher-android:4.20.0") { isTransitive = false }

    // SSH e SFTP nativos (cliente Java puro, fork mantido do JSch): Quil.ssh e o link público sem o Termux
    implementation("com.github.mwiede:jsch:0.2.25")

    // Importar 7z, tar.gz/.bz2/.xz e zip dentro de .exe (RAR e os outros formatos ficam com a libarchive, em native/quilkit)
    implementation("org.apache.commons:commons-compress:1.28.0")
    implementation("org.tukaani:xz:1.13")

    testImplementation("junit:junit:4.13.2")
    testImplementation("com.squareup.okhttp3:mockwebserver:4.12.0")
    testImplementation("org.json:json:20250107")

    androidTestImplementation("com.squareup.okhttp3:mockwebserver:4.12.0")
    androidTestImplementation("androidx.test:runner:1.7.0")
    androidTestImplementation("androidx.test:rules:1.7.0")
    androidTestImplementation("androidx.test.ext:junit:1.3.0")
}
