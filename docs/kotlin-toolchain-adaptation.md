# Adapter le plugin au Kotlin Toolchain — étude de faisabilité

État : étude, rien n'est implémenté. Rédigée le 2026-12-07 contre
[`JetBrains/kotlin-toolchain`](https://github.com/JetBrains/kotlin-toolchain) à `main`
(dernière release `v0.14.1`, 2026-11-19).

## 1. De quoi on parle

Le « Kotlin Toolchain » n'est pas un plugin Gradle : c'est **Amper renommé**, le build tool autonome
de JetBrains (`kotlin build`, `kotlin run`, `kotlin publish`), configuré par des `module.yaml` /
`project.yaml`. Le dépôt `JetBrains/amper` est archivé depuis le 2026-05-29 et redirige vers
`JetBrains/kotlin-toolchain`.

Conséquence immédiate : **il n'exécute aucun plugin Gradle**. La moitié Gradle de ce projet
(`plugin-build/plugin`, 1 100 lignes environ) n'a pas de point d'entrée. Seule la moitié
compiler-plugin peut survivre — et c'est précisément là que vit l'essentiel de la valeur.

Ce qu'il exécute, en revanche, ce sont des **plugins de compilateur Kotlin tiers**, déclarés ainsi :

```yaml
settings:
  kotlin:
    compilerPlugins:
      - id: org.example.my.plugin
        dependency: org.example:my-plugin:1.0.0
        options:
          myKey1: myValue1
```

(`docs/src/user-guide/advanced/kotlin-compiler-plugins.md`, section « Third-party compiler
plugins ». Mécanisme bien présent dans la doc publiée `latest`, soit 0.14.1, et pas seulement
dans `main`. `id` est le `pluginId` du `CommandLineProcessor`, exactement ce que
`SwiftBundlingCommandLineProcessor` expose déjà.)

## 2. Le point d'ancrage existe, et il est au bon endroit

Vérifié dans les sources du toolchain, pas déduit de la doc :

- `sources/amper-cli/src/.../compilation/KotlinCompilerArgs.kt:101-115` construit
  `-Xplugin=<jar>` pour chaque entrée du classpath et `-P plugin:<id>:<clé>=<valeur>` pour chaque
  option.
- `sources/amper-cli/src/.../tasks/native/NativeLinkTask.kt:193` résout les plugins
  (`DownloadCompilerPluginsTask.Result`) et les passe à `kotlinNativeCompilerArgs(...)` ligne 244 —
  donc **au link Kotlin/Native, pas seulement aux compilations**. C'est le phase `LinkerPhase` que
  `PhaseBodyInterception` détourne.
- `NativeCompileKlibTask.kt` reçoit le même traitement, donc un hook côté klib est possible aussi.
- Le compilateur est lancé comme **processus séparé** (`nativeCompiler.compile(processRunner, …)`),
  ce qui ne change rien à l'interception : elle n'a besoin que d'être sur le classpath du
  compilateur.
- `settings.kotlin.freeCompilerArgs` existe (`docs/src/reference/module.md:620`), donc
  `-Xdebug-prefix-map=…` reste exprimable.

Autrement dit : **le compiler-plugin de ce projet pourrait fonctionner sous le Kotlin Toolchain
quasiment tel quel.** Le travail n'est pas d'écrire un nouveau backend, c'est de lui enlever sa
dépendance à Gradle pour ses *entrées*.

## 3. Ce qui disparaît

Les quatre étapes décrites dans `CLAUDE.md` :

| Étape | Aujourd'hui | Sous le Kotlin Toolchain |
| --- | --- | --- |
| 1. `processSwiftSources<Target>` | tâche Gradle, lit `src/<sourceSet>/swift` | **fait** : `BundledSwiftSources` lit le `*.swift` à côté du Kotlin des racines de sources |
| 2. `doLast` du compile Kotlin → Swift dans le klib | tâche Gradle | **fait** : `SwiftBundlingKlibStep`, depuis un `registerDisposable` |
| 3. `BundledSwiftUnpacking` | **déjà dans le compiler-plugin** (point A fait), lit les klibs de la `CompilerConfiguration` | **inchangé** |
| 4. interception de `LinkerPhase` | compiler-plugin | **inchangé** |

Et ce qui n'a tout simplement plus d'objet : `MergeBundledSwiftIntoFatFramework` (pas de
`FatFrameworkTask`), le forçage de la library evolution pour les XCFramework (pas d'XCFramework),
`ExtractCompilerPluginTask` / `CompilerPluginJar` (le toolchain résout le jar depuis Maven lui-même),
et `SkieDetection` (SKIE est un plugin Gradle).

## 4. Architecture proposée : un compiler-plugin autoportant

L'idée directrice : **le compilateur sait déjà tout ce dont le plugin a besoin**. Les trois tâches
Gradle ne font que lui apporter sur un plateau des informations qu'il peut lire lui-même.

**A. Au link — se passer de toute option de chemin. _Fait._** Le plugin recevait
`swiftSourcesDir` et `workDir` en options, remplis par Gradle avec des chemins absolus. Le toolchain
ne peut pas calculer une option : `options:` ne contient que des chaînes statiques écrites à la main.
Mais la `CompilerConfiguration` du link porte déjà la liste des klibs (les `-l…` et le `-Xinclude=`
du klib du module, cf. `KotlinCompilerArgs.kt:408` et `:435`), et le chemin de sortie du framework.

C'est désormais ce que fait `BundledSwiftUnpacking` : il lit les klibs depuis la configuration
(`linkedLibraryPathsKey` / `includedLibraryPathsKey`, renommés en 2.4 — d'où les typealias de compat),
déballe leur Swift dans `work/unpacked-swift`, et `UnpackSwiftSourcesTask` a disparu avec l'option
`swiftSourcesDir`. Le nommage de la tâche Gradle est reproduit à l'identique
(`<origine>/bundled.<origine>.<Source>.swift`) parce que ces chemins relatifs sont les clés de
l'output file map de Swift : les changer jetterait l'état incrémental de tous les consommateurs.
Mesuré sur `:example` : même ensemble de fichiers déballés qu'avant, et une modification d'une seule
source ne recompile que son `.o`.

`workDir` a suivi : `SwiftBundlingWorkLayout.forFramework` dérive le répertoire de travail du chemin
de sortie du framework, en frère du répertoire où le framework est écrit
(`build/bin/<cible>/swift-code-bundling/<binaire>/`). À côté et jamais dedans : ce répertoire est la
sortie de `KotlinNativeLink`, tâche `@CacheableTask`, et l'état incrémental de Swift laissé là
partirait au cache de build pour en revenir périmé. **Le compiler-plugin ne reçoit donc plus aucun
chemin** — seulement les options déclaratives de la section C, celles que le toolchain sait écrire
en YAML.

**B. À la compilation du klib — se passer de `processSwiftSources` et du `doLast`. _Fait._** Les
racines de sources Kotlin se lisent dans la `CompilerConfiguration` (`kotlinSourceRoots`, API CLI
publique, identique de 2.2 à 2.5 — pas besoin des `-Xfragment-sources`). `BundledSwiftSources` y
cherche les `*.swift`, et c'est là qu'une **convention** est arrêtée : *le Swift est à côté du
Kotlin*, ce qui tombe juste pour des répertoires qualifiés par plateforme (`src/`, `src@ios/`) et ne
demande rien à déclarer. Les noms de fichiers en double sont refusés à l'enregistrement du plugin,
donc la compilation échoue proprement.

`SwiftBundlingKlibStep` écrit ensuite les sources dans le klib produit, sous
`default/swift-code-bundling/swift`, depuis un `registerDisposable` — API publique du registrar,
présente de 2.2 à 2.5, donc aucun shim par version. Klib répertoire et klib zip sont tous les deux
gérés, et un klib est reconnu à son manifeste : le plugin est passé à *toutes* les compilations du
module, y compris celle d'un exécutable, qu'il ne faut pas ouvrir comme une archive.

**Les deux moitiés ne se marchent pas sur les pieds** : le plugin Gradle ne met le compiler-plugin
que sur le `compilerPluginClasspath` de la tâche de *link*, donc dans un build Gradle les étapes 1
et 2 côté compilateur ne sont jamais chargées. Un outil qui passe le plugin à toutes les invocations
— le Kotlin Toolchain — obtient les quatre étapes du compilateur seul. Rien ne dit au plugin dans
quel cas il est : il regarde ce que le compilateur produit (klib → 1 et 2, framework → 3 et 4).

**C. Les options restantes sont déclaratives**, donc directement exprimables en YAML :
`swiftVersion`, `swiftLibraryEvolution`, `noClangModuleBreadcrumbs`, `relativeSourcePaths`,
`freeCompilerArgs`. Elles se mappent une pour une sur `options:`.

**D. Le plugin Gradle devient un fournisseur d'options, pas un fournisseur de travail.** Les étapes
1 à 3 étant dans le compilateur, les tâches Gradle correspondantes peuvent être supprimées des deux
côtés : l'extension `swiftCodeBundling { }` garde sa surface publique et ne fait plus que poser les
`-P`. Gradle conserve ce que lui seul peut faire : XCFramework, fat frameworks, détection de SKIE.

Ce refactoring a une valeur propre, indépendamment du toolchain : il supprime trois tâches, la
sérialisation de chemins absolus, et les pièges d'incrémentalité liés aux timestamps
(`syncDirectoryContentIfDifferent`, la copie conditionnelle du header) — le compilateur lit les
klibs, il n'y a plus de répertoire intermédiaire à garder stable.

## 5. Où placer le Swift dans un `module.yaml`

Le toolchain n'a pas de source sets nommés mais des répertoires qualifiés par plateforme :
`src/`, `src@native/`, `src@apple/`, `src@ios/`, `src@iosArm64/`
(`docs/src/user-guide/multiplatform.md:102-108`). La convention naturelle est donc le `.swift` **à
côté du Kotlin** dans `src@ios/`, ce qui tombe bien avec le mécanisme B.

Piège à documenter : un fragment qui ne contiendrait **que** du Swift n'a aucun fichier Kotlin, donc
aucun `-Xfragment-sources` — il serait invisible. Il faut soit au moins un `.kt` dans le fragment,
soit une option explicite de répertoire (relative, et il reste à vérifier le répertoire courant du
processus compilateur).

## 6. Les vrais obstacles

Par ordre d'importance.

1. **Il n'existe pas de produit « framework » dans le Kotlin Toolchain.** La liste des `product:`
   (`docs/src/user-guide/product-types/overview.md`) ne contient ni `ios/framework` ni XCFramework,
   et `settings.native` n'expose que `entryPoint` (`reference/module.md:858-872`). Le seul framework
   produit est `KotlinModules`, construit **par et pour un module `ios/app`** à partir de ce module,
   des modules dont il dépend et de leurs dépendances externes
   (`taskBuilderNative.kt:27-28` : `isIosApp` = plateforme iOS **et** module applicatif).
   Donc : le cas « je publie un XCFramework avec du Swift dedans pour une équipe iOS » n'est pas
   couvert, et ne peut pas l'être avant que JetBrains ajoute un produit framework.
   Le cas qui reste — et il est bon — c'est « mon module `kmp/lib` partagé embarque du Swift qui
   atterrit dans le framework de l'app ». Aujourd'hui c'est impossible : Xcode ne compile que le
   Swift de `src/` du module `ios/app`.
2. **Le toolchain ne compile pas de Swift du tout.** `swiftc` n'apparaît qu'une seule fois dans tout
   l'arbre des sources, dans l'import SwiftPM. La doc est explicite : « Kotlin code is first compiled
   into a single framework per `ios/app` module, and then Swift is compiled using the Xcode
   toolchain », et la compilation conjointe Kotlin+Swift est annoncée comme « not the case yet »
   (`multiplatform.md:384`). Le plugin apporterait donc une capacité que le toolchain n'a pas — mais
   aussi une capacité que JetBrains prévoit d'absorber un jour, exactement comme Swift export absorbe
   une partie de SKIE.
3. **Le plugin doit être déclaré deux fois.** Les `settings:` sont par module : une fois dans chaque
   `kmp/lib` qui porte du Swift (pour l'étape B), une fois dans le `ios/app` (pour le link). Il n'y
   a pas d'application à l'échelle du projet ; un `template` partagé atténue la gêne.
4. **Le jar du compiler-plugin doit redevenir publiable sur Maven.** `dependency:` est une
   coordonnée Maven résolue par le toolchain : l'astuce d'embarquement décidée en 0.3.0 (les quatre
   variantes dans le jar du plugin Gradle) ne s'applique pas. Il faut republier les variantes, avec
   un `artifactId` par version de Kotlin, et une table dans le README puisque l'utilisateur choisit
   lui-même celle qui correspond à sa version. À faire **sans** casser le chemin Gradle, qui doit
   continuer à embarquer : les deux modes de distribution coexistent.
5. **Le toolchain est en preview**, plugins compris (« Support for KMP is limited; the current
   preview is focused on JVM-only projects mostly »). Un commentaire de `KotlinCompilerArgs.kt:101`
   annonce le passage à `-Xcompiler-plugin`, avec un classloader par plugin : notre
   `PhaseBodyInterception`, qui range sa clé de configuration *dans le wrapper installé* justement
   pour que deux copies chargées par des class loaders différents s'accordent, est déjà prête pour
   ça.
6. **Support IDE au mieux** pour les plugins tiers : JetBrains renvoie vers KEFS. Sans impact ici,
   le plugin ne génère aucune déclaration Kotlin.
7. **À vérifier par l'expérience** : le `IncrementalCache` du toolchain déclare `[artifactPath]`
   comme sortie du link. Notre plugin écrit des fichiers supplémentaires *dans* le bundle framework
   (`.swiftmodule`, `-Swift.h`, entrée du module map). Reste à confirmer qu'un link évité ne les
   considère pas comme des intrus.

## 7. La voie de contournement déjà offerte par le toolchain

Il faut la mentionner, parce que c'est ce que JetBrains répondra : `dependencies: - localSwiftPackage:`
permet déjà d'écrire du Swift localement et de l'importer **vers Kotlin** via les modules Clang
(`swiftPMImport.*`). Ce n'est pas le même besoin : ça passe par l'interop Objective-C (donc l'API
Swift pure ne survit pas), ça ne met rien dans le framework Kotlin, et ça impose de maintenir un
`Package.swift` à côté. Mais pour « j'ai besoin d'appeler du Swift depuis Kotlin », c'est la réponse
supportée, et elle est disponible aujourd'hui.

## 8. Recommandation

Trois décisions séparables.

**À faire dans tous les cas (valeur immédiate, sans toolchain) :** le refactoring A + B + D, qui
rend le compiler-plugin autoportant. Il simplifie le chemin Gradle, supprime trois tâches et autant
de pièges d'incrémentalité, et c'est 90 % du travail d'une adaptation au toolchain. Son inconnue
technique — le point B — est levée : voir la section 9.

**À faire ensuite, à coût marginal :** publier les variantes du jar sur Maven, documenter une recette
`module.yaml` expérimentale, et ajouter un test d'intégration qui lance `kotlin build` sur un projet
d'exemple `ios/app` + `kmp/lib`. Cela donne un support « expérimental, non supporté » honnête.

**À ne pas faire maintenant :** un plugin Kotlin Toolchain (`jvm/amper-plugin`). Ses tâches ne
peuvent produire que des sources, des ressources ou des définitions cinterop, le support KMP est
reconnu comme limité, et surtout **la publication de plugins n'existe pas encore** (« Packaging and
publishing plugins » figure dans « Planned for upcoming releases ») : il serait impossible à
distribuer.

Le déclencheur à surveiller pour aller plus loin : l'apparition d'un produit framework/XCFramework
pour les modules bibliothèque, ou la publication des plugins toolchain. Les deux changeraient le
calcul.

## 9. Prototype — ce qui a été vérifié

Le point B a été prototypé et **il fonctionne**. Code : `SwiftBundlingKlibStep` (compiler-plugin),
branché depuis `SwiftBundlingCompilerPluginRegistrar`, plus un câblage temporaire de la tâche de
compilation dans `SwiftCodeBundlingConfigurator`. Le prototype écrit dans
`default/swift-code-bundling/swift-from-compiler`, délibérément pas le répertoire de la tâche
Gradle, pour qu'un build prouve lequel des deux a écrit.

**Le point d'accroche retenu est de l'API publique, pas de la réflexion.**
`ExtensionStorage.registerDisposable(PluginDisposable)` suffit : le disposable est exécuté en fin de
compilation, après l'écriture du klib, et le chemin de sortie est déjà dans la
`CompilerConfiguration` sous la clé que le plugin utilise déjà pour le framework (`OUTPUT`, devenue
`KONAN_OUTPUT_PATH` en 2.4). **Aucune nouvelle option, aucun répertoire de travail, aucun shim de
version** : le même fichier source compile pour 2.2, 2.3, 2.4 et 2.5, vérifié dans les quatre jars.

C'est une bonne surprise, parce que les deux autres voies auraient coûté un shim par version :

| Version | Écriture du klib | Interception |
| --- | --- | --- |
| 2.2, 2.3 | `WriteKlibPhase` (`NamedCompilerPhase`, corps dans `$op`) | `PhaseBodyInterception` marcherait tel quel |
| 2.4, 2.5 | `NativeKlibWritingPipelinePhase` (`PipelinePhase`, `executePhase` final, pas de `$op`) | il faudrait passer par le champ `postactions` |

**Un piège trouvé et corrigé.** Un disposable s'exécute aussi en sortie d'une compilation *échouée*,
et le klib sur le disque est alors celui que le build précédent a laissé : le prototype y écrivait du
Swift, mesuré en cassant volontairement une source de `:example`. Corrigé en testant
`MESSAGE_COLLECTOR_KEY.hasErrors()` avant d'écrire ; revérifié dans les deux sens, rien n'est écrit
après un échec, tout l'est après un succès. Une post-action de phase n'aurait pas eu ce défaut —
c'est le seul avantage qui reste à la voie réflexive.

**Ce qui est démontré :**

- écriture dans un klib **répertoire** — ce que produit le Kotlin Gradle Plugin — vérifiée sur
  `:example` (5 sources Swift, à côté de celles de la tâche Gradle, horodatées après le manifest) ;
- écriture dans un klib **zip** — ce que produirait le Kotlin Toolchain — vérifiée par
  `SwiftBundlingKlibStepTest`, ainsi que la résolution d'un chemin de sortie sans extension et le
  no-op sur une sortie framework ;
- non-régression : `-p plugin-build check validatePlugins` au vert (detekt, ktlint, tests unitaires
  et fonctionnels), et le framework de `:example` contient toujours son Swift (symbole,
  `.swiftmodule`, entrée `module ExampleKit.Swift`).

**Ce qui reste à prouver**, et qui n'est plus l'inconnue risquée :

- ~~le point A, la lecture des klibs depuis la `CompilerConfiguration` au link~~ — **fait**, voir le
  point A de la section 4 ; `UnpackSwiftSourcesTask` et l'option `swiftSourcesDir` n'existent plus ;
- ~~la découverte des sources Swift sans option explicite~~ — **fait**, voir le point B : convention
  « le Swift à côté du Kotlin », racines lues dans `kotlinSourceRoots` ;
- ~~la dérivation de `workDir` depuis le chemin de sortie~~ — **fait** ; l'option a disparu, et avec
  elle la seule option déclarée obligatoire par notre `CommandLineProcessor`.

**Le prototype a été retiré de l'arbre** une fois la mesure faite, et il n'a jamais été commité ;
`SwiftBundlingKlibStep` est sa version définitive, écrite ensuite. Ce qui suit décrit le prototype
tel qu'il était mesuré, et reste la trace de ce qui a été vérifié :

- `SwiftBundlingKlibStep(swiftSourcesDirectory, outputPath)` dans le compiler-plugin — résoudre le
  klib depuis `outputPath` (essayer tel quel puis avec `.klib` ; accepter un répertoire contenant
  `default/manifest`), sortir si ce n'est pas un klib, recopier les `*.swift` sous
  `default/swift-code-bundling/swift`, via `FileSystems.newFileSystem` pour un klib zippé ;
- dans `registerExtensions`, un `registerDisposable` qui appelle l'étape, **précédé** du garde
  `configuration.get(CommonConfigurationKeys.MESSAGE_COLLECTOR_KEY)?.hasErrors() == true → return` ;
- pour l'exercer depuis Gradle le temps de la mesure : ajouter le jar du compiler-plugin au
  `compilerPluginClasspath` de `compilation.compileTaskProvider` et y poser les options
  `swiftSourcesDir` et `workDir`.

Le chemin de sortie se lit avec la clé que le plugin utilise déjà pour le framework
(`frameworkOutputPathKey`), qui est bien renseignée pour une compilation de klib — c'est ce qui rend
l'étape indépendante de Gradle.

### 9.1 Ce qui est vérifié depuis, et comment

`KotlinToolchainStyleIntegrationTest` construit un projet **sans aucun plugin Gradle de ce dépôt** et
passe le jar du compiler-plugin au compilateur Kotlin/Native avec `-Xplugin=`, plus ses options en
`-P plugin:<id>:<clé>=<valeur>` : exactement ce qu'une entrée `compilerPlugins:` d'un `module.yaml`
produit. Trois cas : le Swift à côté du Kotlin arrive dans le klib puis dans le framework (symbole,
`.swiftmodule`, entrée `module <Nom>.Swift`) ; un répertoire de plateforme (`src/iosMain/kotlin`) est
couvert aussi ; deux fichiers de même nom font échouer la compilation avec notre message.

Un détail du harnais qui a coûté un aller-retour : le Kotlin Gradle Plugin transmet les
`freeCompilerArgs` d'une compilation à sa tâche de link, donc les poser *aussi* sur le link passe
chaque option deux fois et le compilateur refuse (`Multiple values are not allowed for plugin
option`). Les poser sur la seule compilation suffit à toucher les deux invocations.

Il ne restait donc, pour un utilisateur du toolchain, que la publication des jars sur un dépôt Maven
que le toolchain sache résoudre — **faite aussi** (§10.2).

## 10. Faire cohabiter les deux façades sur un noyau commun

Question posée : garder le plugin Gradle tel quel, ajouter « le plugin pour le Toolchain », les deux
partageant une base de code. **C'est possible, et la bonne nouvelle est qu'il n'y a pas de second
plugin à écrire.**

### 10.1 Le recadrage

Le Kotlin Toolchain ne consomme pas un *plugin de build* pour ce besoin : il consomme un **plugin de
compilateur Kotlin**, par coordonnées Maven, déclaré dans `module.yaml`. Or le plugin de compilateur
de ce dépôt *est* déjà le moteur de la fonctionnalité. La « façade Toolchain » n'est donc pas un
module à créer : c'est **du YAML écrit par l'utilisateur, plus un jar publié**.

Le noyau commun existe aussi déjà, et il est propre par construction : `plugin-build/compiler-plugin`
ne déclare que `compileOnly(kotlin("stdlib"))` et `kotlin-native-compiler-embeddable` — aucune classe
Gradle ne peut y entrer. La structure cible est donc la structure actuelle :

```
plugin-build/
  compiler-plugin/              le noyau, sans Gradle, compilé en 4 variantes Kotlin
  compiler-plugin-kotlin-2.2/   satellites : mêmes sources, compilateur plus ancien
  compiler-plugin-kotlin-2.3/
  compiler-plugin-kotlin-2.4/
  plugin/                       façade Gradle — inchangée
```

Aucun nouveau projet Gradle pour la façade. Un seul ajout de structure est nécessaire, et c'est pour
les **tests** (§10.5).

### 10.2 Le seul vrai changement structurel — _fait_

Le jar du noyau n'était résolvable par personne : aucun satellite n'appliquait `maven-publish`, et
`CompilerPluginJar` va chercher les quatre jars dans les ressources du jar Gradle. C'était délibéré et
documenté — 0.2.0 avait publié le plugin Gradle seul, et les consommateurs échouaient sur
`compiler-plugin-kotlin-2.4:0.2.0` introuvable.

Il ne s'agissait pas de revenir sur cette décision mais de **rendre les deux vraies en même temps** :
le bug de 0.2.0 était « le plugin Gradle *référence* un artefact que personne ne publie ».
L'embarquement a supprimé la référence ; publier ajoute l'artefact **sans réintroduire la référence**.
Les deux sont indépendants, à une condition désormais écrite noir sur blanc dans `CLAUDE.md` : *le
plugin Gradle continue d'extraire sa copie embarquée et ne résout jamais une coordonnée*.
`embeddedCompilerPlugins` garde ses `project(":compiler-plugin-kotlin-$variant")` ; l'interdit porte
sur la *dépendance* du plugin Gradle à une variante publiée, pas sur sa publication.

Ce qui a été mis en place : chaque satellite applique `com.vanniktech.maven.publish` et déclare ses
`coordinates(...)` avec l'`artifactId` qu'il portait déjà (`base.archivesName`), le POM vient des
propriétés `POM_*` de `plugin-build/gradle.properties`, et `signAllPublications()` est conditionnée à
la présence d'une clé de signature — sans quoi un `publishToMavenLocal` exigerait GPG, alors que c'est
précisément par là qu'on essaie le chemin Toolchain en local. Le workflow de release pousse sur
Central **après** `publishPlugins` : aucun des deux dépôts n'accepte deux fois la même version, et une
version Central grillée coûterait une release.

**Le coût réel est là** : `:plugin` se publie via le Plugin Portal (`pluginPublish`), d'où une
coordonnée `dependency:` ne se résout pas — ce dépôt est généralement déclaré pour les plugins
seulement. Les variantes passent donc par Maven Central : un **second canal de publication**, avec
signature PGP, identifiants Central (`ORG_GRADLE_PROJECT_mavenCentral*` et
`ORG_GRADLE_PROJECT_signingInMemoryKey*` en secrets GitHub), une étape de plus en CI, et cinq
artefacts par release au lieu d'un. Le dépôt créé par `publishToMavenCentral` reste à publier à la
main depuis le Central Portal ; `publishAndReleaseToMavenCentral` supprimerait ce garde-fou.

### 10.3 Sans les points A et B, la façade Toolchain ne sert à rien — _les deux sont faits_

Le noyau ne faisait que l'étape 4 (le link) ; les étapes 1 à 3 étaient des tâches Gradle. Un
utilisateur Toolchain qui aurait déclaré le plugin aurait obtenu un framework **sans son Swift**, et
silencieusement — exactement le mode de défaillance qui vaut à ce dépôt sa recette de vérification.
Les points A et B n'étaient donc pas des améliorations, mais la condition d'entrée.

Les deux sont faits, et vérifiés sans aucun plugin Gradle (§9.1). C'est aussi ce qui *crée* la base de
code partagée demandée : le noyau fait désormais les quatre étapes, et la façade Gradle garde la
configuration plus ce que Gradle seul sait faire — XCFramework, fat frameworks, détection de SKIE.

### 10.4 Trois asymétries à assumer

**Le choix de la variante.** `CompilerPluginJar.variantFor()` lit `getKotlinPluginVersion()` et
retombe sur la plus récente ; le Toolchain n'a pas d'équivalent, `dependency:` est une chaîne figée.
L'utilisateur écrit donc `compiler-plugin-kotlin-2.5:<version>` et l'accorde lui-même à son
`settings.kotlin.version`. À documenter dans la table du README, avec une colonne de coordonnées. Et
à rattraper là où c'est possible : **le noyau peut comparer la version du compilateur qui l'héberge à
celle contre laquelle il a été compilé et échouer avec un message clair** plutôt que par un
`NoSuchMethodError`. C'est un gain pour le chemin Gradle aussi, qui souffre aujourd'hui du même défaut
sur la retombée « Kotlin plus récent ».

**Les constantes dupliquées.** `SwiftBundling` (Gradle) et `SwiftBundlingPluginIds` (noyau) le sont
par nécessité. Un module commun est techniquement possible — le Toolchain résout les dépendances
transitives d'un plugin — mais il coûte un cinquième artefact publié par release pour une douzaine de
chaînes, et devrait aussi être embarqué dans le jar Gradle. Le gain de maintenance cherché est mieux
servi par un **test qui assère que les deux jeux concordent** : « change l'un, change l'autre » cesse
d'être une consigne et devient un build rouge.

**Ce qu'un utilisateur Toolchain ne pourra jamais avoir**, et qu'il ne faut donc pas promettre :
le forçage de la library evolution pour les XCFramework, la fusion des fat frameworks, la détection de
SKIE — tous des concepts du modèle Gradle. Et plus fondamentalement, le Toolchain n'a aucun produit
framework ou XCFramework (§6) : le seul scénario servi est « du Swift dans un `kmp/lib` qui atterrit
dans le framework `KotlinModules` de l'`ios/app` ».

### 10.5 Les tests — _fait_

Le chemin Toolchain est hors de portée de TestKit. Le dépôt avait déjà le précédent qu'il fallait :
`kotlinVersionTest` publie dans `mavenLocal` et résout le plugin « comme un vrai consommateur ». Le
lot `toolchainTest` fait de même avec le vrai CLI : la variante qui correspond au Kotlin épinglé est
publiée dans `mavenLocal`, le CLI est résolu comme un artefact ordinaire
(`org.jetbrains.kotlin:kotlin-cli:<version>:dist@tgz`, dépôt JetBrains filtré par `exclusiveContent`),
et `ToolchainProject` écrit le projet puis lance `/bin/sh <dist>/bin/launcher.sh` — ce que
fait aussi le wrapper officiel.

Trois exigences du CLI, trouvées à l'exécution : il veut connaître le script wrapper dont il est
parti (`KOTLIN_CLI_WRAPPER_PATH`), et ce wrapper doit déclarer `kotlin_cli_version` **et**
`kotlin_cli_sha256`, qu'il relit lui-même. La distribution n'en contient aucun, donc le harnais en
écrit un.

Le cas de bout en bout porte sur `example-toolchain/`, l'exemple versionné à la racine du dépôt :
le lot le recopie et lui ajoute une seule ligne, un dépôt `mavenLocal`, donc ce qui est testé est le
YAML que le consommateur recopie. Chaque framework `KotlinModules` de l'`ios/app` — un par
plateforme, `iosArm64` comme `iosSimulatorArm64`, chacun issu d'une compilation Swift distincte —
doit contenir le Swift de la lib : symbole, `.swiftmodule`, entrée `module KotlinModules.Swift`, y
compris celui du répertoire `src@ios`, plus l'assertion inverse, que le `main.swift` de l'app n'y est
pas. Le test ne
lance que la tâche framework (`kotlin task :app:framework…`) : tout ce qui suit est Xcode compilant
l'app, et le travail du plugin s'arrête au framework. Pas de `module.xcodeproj` nécessaire, donc,
contrairement à ce que cette étude supposait.

Comme rien d'autre n'est réécrit, l'exemple doit épingler la version de Kotlin et celle du plugin que
ce dépôt produit — une release le laisserait sinon réclamer un artefact inexistant. C'est vérifié
dans le lot `test`, sur toute machine et à chaque changement, parce que `toolchainTest` ne tourne que
sur macOS et sur `main`. Il reste deux fixtures écrites par le harnais, pour les cas qu'un exemple
dit mal : un seul module, et un artefact volontairement faux.

C'est la différence entre « on supporte le Toolchain » et « on croit que ça marche ».

### 10.6 Chemin, premier pas utile seul

1. ~~Refactoring A + B : le noyau devient autosuffisant~~ — **fait**, et utile au chemin Gradle
   aussi : trois tâches en moins, plus aucun chemin absolu sérialisé.
2. ~~Garde-fou de version dans le noyau~~ — **fait** : chaque variante embarque la version de
   Kotlin contre laquelle elle est compilée, et `CompilerVersionGuard` la compare à celle du
   compilateur qui la charge. Erreur si le compilateur est plus ancien que la variante (le mauvais
   artefact, choisi à la main), simple avertissement s'il est plus récent — c'est le repli délibéré
   du chemin Gradle. Utile aux deux chemins, indispensable à celui du toolchain.
3. ~~Test de concordance des constantes~~ — **fait** : `SharedConstantsTest` relit l'id du plugin,
   les noms d'options et le chemin du Swift dans le klib depuis les jars embarqués, par réflexion, et
   échoue si les deux moitiés divergent.
4. ~~`maven-publish` sur les quatre satellites, embarquement inchangé, et mise en place de
   Central~~ — **fait** (§10.2). Il reste à poser les quatre secrets GitHub et à publier le dépôt
   depuis le Central Portal à la première release.
5. README et docs : table des coordonnées par version de Kotlin. (README : section « With the Kotlin
   Toolchain » écrite puis resserrée, l'avertissement sur le point 4 retiré, et elle renvoie
   maintenant à `example-toolchain/` plutôt que de faire recopier de la prose.)
6. ~~Le lot `toolchainTest` — le vrai CLI `kotlin` sur un projet versionné~~ — **fait** (§10.5).
   `KotlinToolchainStyleIntegrationTest` couvre ce que le compilateur fait seul ; ce lot couvre ce que
   le toolchain fait autour. macOS, Xcode, et un téléchargement de distribution : CI sur `main` seul.
7. Annoncer le support — pas avant 6.

Ce qui empire, dit franchement : cinq artefacts et deux canaux de publication par release, une
asymétrie de choix de version poussée vers l'utilisateur, un lot de tests lent et réservé à macOS, et
une règle de publication subtile dans `CLAUDE.md` qu'il faut écrire assez précisément pour qu'elle
survive.

## 11. Sources

- Doc publiée : https://kotlin-toolchain.org/latest/ (`latest` = 0.14.1)
- Dépôt : https://github.com/JetBrains/kotlin-toolchain (`main`, release `v0.14.1` du 2026-11-19)
- `docs/src/user-guide/advanced/kotlin-compiler-plugins.md`
- `docs/src/user-guide/product-types/{overview,ios-app,kmp-lib}.md`
- `docs/src/user-guide/multiplatform.md`, `docs/src/user-guide/dependencies.md`
- `docs/src/user-guide/plugins/overview.md`, `docs/src/user-guide/plugins/topics/tasks.md`
- `docs/src/reference/module.md`
- `sources/amper-cli/src/org/jetbrains/amper/compilation/{KotlinCompilerArgs,KotlinCompilerPlugins}.kt`
- `sources/amper-cli/src/org/jetbrains/amper/tasks/native/{NativeLinkTask,taskBuilderNative}.kt`
