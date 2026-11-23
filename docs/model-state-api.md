# 脚本模型状态

Forge 1.20.1 的服务端事件可以通过 `com.shiroha.mmdskin.api.ModelStateApi` 为玩家或受 MMDskin 渲染的生物设置模型与动作。女仆使用她自己的模型绑定入口。

`setState(entity, modelId, animationId, loop)` 接受模型目录名和不含扩展名的动作 ID。动画 ID 可留空以继续使用默认动作。`loop=false` 播放至最后一帧并保持。相同状态重复提交不会重播。`getState(entity)` 返回当前脚本状态，`clearState(entity)` 恢复原有选模和动作。

请在逻辑服务端线程调用。返回值表示请求是否被服务端接受。状态随实体在内存中保存，观察该实体的客户端按本地资源播放。各客户端需要使用相同的 `3d-skin/EntityPlayer/<modelId>` 目录名和动作 ID。实体卸载后重新创建、玩家重新登录及服务端重启后，脚本可按游戏规则重新提交状态。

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
