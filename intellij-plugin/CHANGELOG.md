<!-- Keep a Changelog guide -> https://keepachangelog.com -->

# Intellij-spigradle Changelog

## [Unreleased]

### Added

- *Spigradle* New Project generator for Paper, BungeeCord and NukkitX, with platform and Spigradle versions read from
  their repositories, Kotlin DSL builds on the typst-io version catalogs, typst-io library options, plugin description
  fields, the Paper debug server and sample code
- bukkit-view preview: a gutter icon on functions returning a `ChestView` that runs them on MockBukkit and draws the
  GUI with the game's textures in the *Bukkit View* tool window, where the view can be clicked
- The preview fills in the function's parameters and the constructor of its class with defaults, samples and mocks; the
  values can be changed in the *Arguments* tree of the tool window
- Settings page under *Tools | Spigradle*
