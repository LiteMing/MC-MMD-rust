# 脚本模型状态

Forge 1.20.1 的服务端事件可以通过 `com.shiroha.mmdskin.api.ModelStateApi` 为玩家或受 MMDskin 渲染的生物设置模型与动作。女仆使用她自己的模型绑定入口。

`setState(entity, modelId, animationId, loop)` 接受模型目录名和不含扩展名的动作 ID。动画 ID 可留空以继续使用默认动作。`loop=false` 播放至最后一帧并保持。相同状态重复提交不会重播。`getState(entity)` 返回当前脚本状态，`clearState(entity)` 恢复原有选模和动作。

请在逻辑服务端线程调用。实体绑定随 NBT 保存，玩家重生时继承。各客户端需要相同的模型目录名和动作 ID。

## 玩家自选与剧情绑定

- F8 和快捷槽切换本人模型需要权限等级 2。服务端确认后才保存个人偏好，选回原版也走相同流程。登录和周期外观声明会保留现有实体绑定。
- 选择器代选、无动画的 `/mmdskin set model <目标> <模型>` 和 `assignModel(entity, modelId)` 属于普通绑定。有权限的玩家主动自选时解除该绑定。
- 对玩家使用 `setState`、`/mmdskin state set` 或带动画的 `/mmdskin set model` 会强制绑定。选择器和快捷槽受此限制。剧情结束时用 `clearState` 或 `/mmdskin state clear <目标>` 解除。脚本可用 `isForced(entity)` 查询。
- 旧档缺少 `forced` 标记时，带动画的玩家绑定按强制处理，其余按普通处理。旧的无动画剧情需由脚本重新调用 `setState` 标记。新档显式保存标记，单独增删动画保留原归属。

## KubeJS

以下示例可放在 `kubejs/server_scripts`，用羽毛应用测试状态，用纸清除。

```js
const ModelState = Java.loadClass('com.shiroha.mmdskin.api.ModelStateApi')

ItemEvents.rightClicked('minecraft:feather', event => {
    ModelState.setState(event.player, '宝改-幽々子', 'gaitWalkNorth', true)
})

ItemEvents.rightClicked('minecraft:paper', event => {
    ModelState.clearState(event.player)
})
```

## 管理命令

命令需要权限等级 2，支持实体选择器和带引号的目录名。

```mcfunction
/mmdskin state set @s "宝改-幽々子" "gaitWalkNorth" true
/mmdskin state set @e[type=minecraft:zombie,limit=1,sort=nearest] "宝改-幽々子" "land" false
/mmdskin state clear @s
```
