# Player PMX bone attachments / 玩家 PMX 骨骼挂点

## 中文

NPC、女仆及其他绑定 PMX 的生物可通过 `EntityBoneAttachmentApi.findWorldTransform(living, modelId, boneName)` 和 `findWorldPosition` 查询。传入实际选中的模型 ID 和要查询的骨名。下述渲染时机、坐标系和失效规则同样适用。

Forge 和 Fabric 的客户端效果可以调用 `com.shiroha.mmdskin.api.PlayerBoneAttachmentApi`。传入客户端 `Player`、该玩家当前使用的完整模型 ID，以及效果配置中指定的骨名。主模型可用它的目录 ID，变体须传入其独立 ID。

两个接口均优先按原名查询，查不到时才尝试同一人体关节的已知别名。例如，`左足` 可匹配 `左足Ｄ`，`上半身2` 可匹配 `Chest`。脊柱、胸部和上胸各自独立。如果请求的关节缺失，查询返回空结果。

- `findWorldTransform(player, modelId, boneName)` 返回 `Optional<Matrix4d>`。矩阵将 MMDskin 运行时骨骼局部坐标映射到 Minecraft 绝对世界坐标，包含根节点的平移、身体朝向和各层缩放。返回矩阵归调用方持有。
- `findWorldPosition(player, modelId, boneName)` 返回 `Optional<Vec3>`，即骨骼原点在世界中的方块坐标。需要相机相对坐标的效果可以减去相机位置。

请在渲染线程调用。查询窗口从该玩家在当前世界渲染 pass 的 MMDskin 模型渲染完成后开始，到该 pass 返回为止。Forge 可在 `RenderLevelStageEvent.Stage.AFTER_ENTITIES` 查询，Fabric 可在 `WorldRenderEvents.AFTER_ENTITIES` 查询。客户端 tick、玩家渲染前、世界渲染退出后、阴影 pass 及 GUI 预览均返回空结果。

骨骼矩阵取自动画、IK 和已启用的骨骼物理求值后的姿态，世界变换含该 pass 的潜行和第一人称偏移。限频时使用该 pass 沿用的已求值姿态。首次求值前、模型未加载或更换、玩家已移除、骨骼缺失及姿态失效时均返回 `Optional.empty()`。GPU 布料处理移动的是网格顶点，挂点仍随骨骼移动。

## English

Use `EntityBoneAttachmentApi.findWorldTransform(living, modelId, boneName)` or `findWorldPosition` for PMX-bound living entities, including NPCs and maids. Supply the selected model ID and the requested bone name. The same render window, coordinates and invalidation rules apply.

Client effects on Forge and Fabric can call `com.shiroha.mmdskin.api.PlayerBoneAttachmentApi`. Pass the client `Player`, the full model ID currently selected for that player, and the bone name from your effect configuration. Use the specific ID for a variant and the folder ID for its primary model.

Both APIs try the exact model name first, then known aliases for that same humanoid joint. For example, `左足` can resolve to `左足Ｄ`, and `上半身2` can resolve to `Chest`. Spine, chest, and upper chest are separate joints. A missing requested joint returns empty.

- `findWorldTransform(player, modelId, boneName)` returns an `Optional<Matrix4d>`. The matrix maps bone-local coordinates in the MMDskin runtime basis to absolute Minecraft world coordinates, including root translation, body orientation, and scale. The caller owns the returned matrix.
- `findWorldPosition(player, modelId, boneName)` returns an `Optional<Vec3>` for the origin of the bone in world blocks. Effects that take camera-relative coordinates can subtract the camera position.

Call on the render thread after MMDskin finishes rendering the player model in the current world pass and before that pass returns. Use `RenderLevelStageEvent.Stage.AFTER_ENTITIES` on Forge or `WorldRenderEvents.AFTER_ENTITIES` on Fabric. Client ticks, queries before the player render or after the world pass, shadow passes, and GUI previews return empty.

The bone matrix includes the evaluated animation, IK, and enabled skeletal physics. The world transform includes the crouch and first-person render offsets for that pass. When updates are throttled, the attachment uses the evaluated pose held for that pass. Queries return `Optional.empty()` before the first evaluation, when a model is missing or replaced, when a player is removed, when a bone is missing, or when the pose has become invalid. GPU mesh cloth moves vertices while the attachment follows the skeleton.

```java
PlayerBoneAttachmentApi.findWorldPosition(player, selectedModelId, configuredBoneName)
        .ifPresent(effect::setWorldPosition);
```
