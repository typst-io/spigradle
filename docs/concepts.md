# Concepts

## Main Class Detection

Spigradle automatically detects your plugin's main class using bytecode analysis with ASM (a Java bytecode manipulation framework). This eliminates the need to manually specify the main class in your build configuration.

### How it works

The detection process follows these steps:

1. **Bytecode Scanning**: Scans all compiled `.class` files using ASM's ClassReader
- Uses optimized flags (`SKIP_CODE`, `SKIP_DEBUG`, `SKIP_FRAMES`) for faster processing
- Only extracts class metadata (name, superclass, access modifiers)

2. **Class Hierarchy Building**: For each class file, extracts:
- Class name (e.g., `com/example/MyPlugin`)
- Superclass name (e.g., `org/bukkit/plugin/java/JavaPlugin`)
- Access modifiers (public, abstract, final, etc.)

3. **Detection Context**: All discovered classes are registered in a directed graph structure
- Maintains class inheritance relationships
- Enables efficient traversal of the class hierarchy

4. **Main Class Resolution**: Traverses the inheritance graph to find a valid main class:
- Must be a **non-abstract, public** class
- Must directly or indirectly extend/implement the platform-specific base class
- If there are multiple candidates, nothing is detected and a warning lists them; set `main` manually in that case

5. **Result Integration**: The detected class name is automatically set as the `main` property in:
- `plugin.yml` for Paper/Nukkit, and `paper-plugin.yml` if it's generated
- `bungee.yml` for BungeeCord

### Platform-specific detection targets

| Platform   | Detected Base Class                         | Task Name                  |
|------------|---------------------------------------------|----------------------------|
| Paper      | `org.bukkit.plugin.java.JavaPlugin`         | `detectPaperEntrypoints`   |
| BungeeCord | `net.md_5.bungee.api.plugin.Plugin`         | `detectBungeeEntrypoints`  |
| NukkitX    | `cn.nukkit.plugin.PluginBase`               | `detectNukkitEntrypoints`  |

### Key features

- **Automatic**: No manual configuration required in most cases
- **Up-to-date checks**: Skipped while the `.class` files are unchanged
- **Gradle-native**: Fully integrated with Gradle's incremental compilation
- **Smart**: Understands complex inheritance hierarchies

### Manual override

If you need to manually specify the main class (e.g., multiple valid candidates), you can override the detection:

**Groovy:**
```groovy
paper {
    main = 'com.example.MyCustomMain'
}
```

**Kotlin:**
```kotlin
paper {
    main = "com.example.MyCustomMain"
}
```

### Technical details

For a contributor, internal usage:

- **Implementation**: [`SubclassDetection`](https://docs.typst.io/spigradle/latest/spigradle/io.typst.spigradle/-subclass-detection/index.html) task
- **Detection framework**: `io.typst.spigradle.core.detection` package
  - `ClassDefinition` - Represents class metadata
  - `DetectionContext` - Manages detection state and class graph
  - `DirectedGraph` - Graph utilities for class hierarchy traversal
- **Bytecode library**: ASM
