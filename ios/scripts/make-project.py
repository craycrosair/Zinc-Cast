import hashlib
def i(n): return hashlib.md5(n.encode()).hexdigest()[:24].upper()
o=[]
def obj(name,body): o.append(f"\t\t{i(name)} /* {name} */ = {{{body}}};")
P=i
cfg_common='''ALWAYS_SEARCH_USER_PATHS = NO; CLANG_ENABLE_MODULES = YES; CLANG_ENABLE_OBJC_ARC = YES; ENABLE_USER_SCRIPT_SANDBOXING = YES; IPHONEOS_DEPLOYMENT_TARGET = 17.0; SDKROOT = iphoneos; SUPPORTED_PLATFORMS = "iphoneos iphonesimulator"; SWIFT_VERSION = 5.0; TARGETED_DEVICE_FAMILY = "1,2"; ARCHS = arm64; MARKETING_VERSION = 0.4.0; CURRENT_PROJECT_VERSION = 40021; CODE_SIGN_STYLE = Automatic; DEVELOPMENT_TEAM = ""; '''
def configs(owner, common, dbg="", rel=""):
    for n,x in (("Debug",dbg),("Release",rel)):
        obj(f"{owner} {n}", f"isa = XCBuildConfiguration; name = {n}; buildSettings = {{{common} {x}}}; ")
    obj(f"{owner} configs", f"isa = XCConfigurationList; buildConfigurations = ({P(owner+' Debug')}, {P(owner+' Release')}); defaultConfigurationIsVisible = 0; defaultConfigurationName = Release; ")
configs("project", cfg_common,
  'ENABLE_TESTABILITY = YES; GCC_OPTIMIZATION_LEVEL = 0; ONLY_ACTIVE_ARCH = YES; SWIFT_OPTIMIZATION_LEVEL = "-Onone"; SWIFT_ACTIVE_COMPILATION_CONDITIONS = "DEBUG $(inherited)"; DEBUG_INFORMATION_FORMAT = dwarf; ',
  'SWIFT_COMPILATION_MODE = wholemodule; VALIDATE_PRODUCT = YES; DEBUG_INFORMATION_FORMAT = "dwarf-with-dsym"; DEAD_CODE_STRIPPING = YES; ')
configs("ZincCore", 'PRODUCT_NAME = ZincCore; PRODUCT_BUNDLE_IDENTIFIER = com.zinccast.core; MACH_O_TYPE = staticlib; GENERATE_INFOPLIST_FILE = YES; DEFINES_MODULE = YES; SKIP_INSTALL = YES; CODE_SIGNING_ALLOWED = NO; SWIFT_STRICT_CONCURRENCY = minimal; ')
configs("ZincCast", 'PRODUCT_NAME = "Zinc Cast"; PRODUCT_MODULE_NAME = ZincCast; PRODUCT_BUNDLE_IDENTIFIER = com.zinccast.app; INFOPLIST_FILE = Info.plist; GENERATE_INFOPLIST_FILE = NO; ASSETCATALOG_COMPILER_APPICON_NAME = AppIcon; SWIFT_DEFAULT_ACTOR_ISOLATION = MainActor; SWIFT_UPCOMING_FEATURE_NONISOLATED_NONSENDING_BY_DEFAULT = YES; LD_RUNPATH_SEARCH_PATHS = "$(inherited) @executable_path/Frameworks"; ENABLE_PREVIEWS = NO; ')
configs("ZincCastUITests", 'PRODUCT_NAME = ZincCastUITests; PRODUCT_BUNDLE_IDENTIFIER = com.zinccast.app.uitests; GENERATE_INFOPLIST_FILE = YES; TEST_TARGET_NAME = ZincCast; SWIFT_STRICT_CONCURRENCY = minimal; ')
# files
obj("ZincCoreFFI.xcframework","isa = PBXFileReference; lastKnownFileType = wrapper.xcframework; path = Build/ZincCoreFFI.xcframework; sourceTree = \"<group>\"; ")
obj("ZincCore.swift","isa = PBXFileReference; lastKnownFileType = sourcecode.swift; name = ZincCore.swift; path = ../rust/bindings/swift/ZincCore.swift; sourceTree = \"<group>\"; ")
obj("Info.plist","isa = PBXFileReference; lastKnownFileType = text.plist.xml; path = Info.plist; sourceTree = \"<group>\"; ")
for n,t,p in (("ZincCore.framework","wrapper.framework","ZincCore.framework"),("ZincCast.app","wrapper.application",'"Zinc Cast.app"'),("ZincCastUITests.xctest","wrapper.cfbundle","ZincCastUITests.xctest")):
    obj(n,f"isa = PBXFileReference; explicitFileType = {t}; includeInIndex = 0; path = {p}; sourceTree = BUILT_PRODUCTS_DIR; ")
for n in ("App","UITests"):
    obj(n,f"isa = PBXFileSystemSynchronizedRootGroup; path = {n}; sourceTree = \"<group>\"; ")
obj("Products",f"isa = PBXGroup; children = ({P('ZincCore.framework')}, {P('ZincCast.app')}, {P('ZincCastUITests.xctest')}); name = Products; sourceTree = \"<group>\"; ")
obj("main",f"isa = PBXGroup; children = ({P('App')}, {P('UITests')}, {P('Info.plist')}, {P('ZincCore.swift')}, {P('ZincCoreFFI.xcframework')}, {P('Products')}); sourceTree = \"<group>\"; ")
# packages
obj("kit package",'isa = XCLocalSwiftPackageReference; relativePath = ZincCastKit; ')
obj("kit product",'isa = XCSwiftPackageProductDependency; productName = ZincCastKit; ')
# build files
obj("bf core swift",f"isa = PBXBuildFile; fileRef = {P('ZincCore.swift')}; ")
obj("bf ffi core",f"isa = PBXBuildFile; fileRef = {P('ZincCoreFFI.xcframework')}; ")
obj("bf ffi app",f"isa = PBXBuildFile; fileRef = {P('ZincCoreFFI.xcframework')}; ")
obj("bf core app",f"isa = PBXBuildFile; fileRef = {P('ZincCore.framework')}; ")
obj("bf kit app",f"isa = PBXBuildFile; productRef = {P('kit product')}; ")
def phase(n,isa,files=()): obj(n,f"isa = {isa}; buildActionMask = 2147483647; files = ({', '.join(P(f) for f in files)}); runOnlyForDeploymentPostprocessing = 0; ")
phase("core sources","PBXSourcesBuildPhase",["bf core swift"]); phase("core frameworks","PBXFrameworksBuildPhase",["bf ffi core"])
phase("app sources","PBXSourcesBuildPhase"); phase("app resources","PBXResourcesBuildPhase"); phase("app frameworks","PBXFrameworksBuildPhase",["bf ffi app","bf core app","bf kit app"])
phase("ui sources","PBXSourcesBuildPhase"); phase("ui frameworks","PBXFrameworksBuildPhase")
def dep(n,target):
    obj(n+" proxy",f"isa = PBXContainerItemProxy; containerPortal = {P('project')}; proxyType = 1; remoteGlobalIDString = {P(target+' target')}; remoteInfo = {target}; ")
    obj(n,f"isa = PBXTargetDependency; target = {P(target+' target')}; targetProxy = {P(n+' proxy')}; ")
dep("app needs core","ZincCore"); dep("ui needs app","ZincCast")
def target(n,phases,deps,prod,typ,extra=""):
    obj(n+" target",f"isa = PBXNativeTarget; name = {n}; productName = {n}; buildConfigurationList = {P(n+' configs')}; buildPhases = ({', '.join(P(p) for p in phases)}); buildRules = (); dependencies = ({', '.join(P(d) for d in deps)}); productReference = {P(prod)}; productType = \"{typ}\"; {extra}")
target("ZincCore",["core sources","core frameworks"],[],"ZincCore.framework","com.apple.product-type.framework")
target("ZincCast",["app sources","app frameworks","app resources"],["app needs core"],"ZincCast.app","com.apple.product-type.application",f"fileSystemSynchronizedGroups = ({P('App')}); packageProductDependencies = ({P('kit product')}); ")
target("ZincCastUITests",["ui sources","ui frameworks"],["ui needs app"],"ZincCastUITests.xctest","com.apple.product-type.bundle.ui-testing",f"fileSystemSynchronizedGroups = ({P('UITests')}); ")
obj("project",f"isa = PBXProject; attributes = {{BuildIndependentTargetsInParallel = 1; LastUpgradeCheck = 2700; TargetAttributes = {{{P('ZincCastUITests target')} = {{TestTargetID = {P('ZincCast target')}; }}; }}; }}; buildConfigurationList = {P('project configs')}; developmentRegion = en; hasScannedForEncodings = 0; knownRegions = (en, Base); mainGroup = {P('main')}; minimizedProjectReferenceProxies = 1; packageReferences = ({P('kit package')}); preferredProjectObjectVersion = 77; productRefGroup = {P('Products')}; projectDirPath = \"\"; projectRoot = \"\"; targets = ({P('ZincCast target')}, {P('ZincCore target')}, {P('ZincCastUITests target')}); ")
open("ios/ZincCast.xcodeproj/project.pbxproj","w").write("// !$*UTF8*$!\n{\n\tarchiveVersion = 1;\n\tclasses = {};\n\tobjectVersion = 77;\n\tobjects = {\n"+"\n".join(o)+f"\n\t}};\n\trootObject = {P('project')} /* project */;\n}}\n")
def ref(t,b): return f'<BuildableReference BuildableIdentifier="primary" BlueprintIdentifier="{P(t+" target")}" BuildableName="{b}" BlueprintName="{t}" ReferencedContainer="container:ZincCast.xcodeproj"/>'
app=ref("ZincCast","Zinc Cast.app"); ui=ref("ZincCastUITests","ZincCastUITests.xctest")
open("ios/ZincCast.xcodeproj/xcshareddata/xcschemes/ZincCast.xcscheme","w").write(f'''<?xml version="1.0" encoding="UTF-8"?>
<Scheme LastUpgradeVersion="2700" version="1.7">
  <BuildAction parallelizeBuildables="YES" buildImplicitDependencies="YES"><BuildActionEntries>
    <BuildActionEntry buildForTesting="YES" buildForRunning="YES" buildForProfiling="YES" buildForArchiving="YES" buildForAnalyzing="YES">{app}</BuildActionEntry>
  </BuildActionEntries></BuildAction>
  <TestAction buildConfiguration="Debug" selectedDebuggerIdentifier="" selectedLauncherIdentifier="Xcode.IDEFoundation.Launcher.PosixSpawn" shouldUseLaunchSchemeArgsEnv="YES">
    <Testables><TestableReference skipped="NO">{ui}</TestableReference></Testables></TestAction>
  <LaunchAction buildConfiguration="Debug" selectedDebuggerIdentifier="Xcode.DebuggerFoundation.Debugger.LLDB" selectedLauncherIdentifier="Xcode.DebuggerFoundation.Launcher.LLDB" launchStyle="0" useCustomWorkingDirectory="NO" ignoresPersistentStateOnLaunch="NO" debugDocumentVersioning="YES" allowLocationSimulation="YES">
    <BuildableProductRunnable runnableDebuggingMode="0">{app}</BuildableProductRunnable></LaunchAction>
  <ArchiveAction buildConfiguration="Release" revealArchiveInOrganizer="YES"/>
</Scheme>
''')
