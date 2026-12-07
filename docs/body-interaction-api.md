# PMX 身体互动 / PMX body interaction

默认按鼠标中键可以连续触摸自己、其他玩家、盔甲架及 NPC 已加载的 PMX 模型。目标须在玩家四格内可见。与原版选取方块共用中键时，瞄准可达的 PMX 实体会打开互动，瞄准方块或普通实体会执行选取；准星落空时仍可打开附近模型。界面内用中键拖动平移镜头，右键拖动环绕。按住 Shift＋左键滑过多个实体，鼠标会选中最前面的可见表面。跨实体时，旧接触结束，新接触开始。Ctrl＋左键拉动衣物，Alt＋左键调整形态键，两者锁定首次命中的实体直到松手。松开后衣物交回物理，形态键保留在当前模型实例。Esc 关闭。客户端也可以在游戏线程调用 `BodyInteractionScreen.open(UUID)` 指定初始焦点，返回是否成功。

Press the middle mouse button (rebindable) to interact with visible PMX models within four blocks, including your own player, other players, armor stands and mobs. With the default bindings, aiming at a block or a non-PMX entity keeps vanilla pick. Middle-drag pans the camera, right-drag orbits, and Esc closes the screen. Hold Shift and drag across actors to stroke the frontmost visible surface. Crossing to another actor ends the old contact and begins a new one. Ctrl-drag pulls cloth and Alt-drag adjusts a morph on the initially selected actor until release.

## 服务端事件 / Server events

客户端互动界面扩展可调用当前 `BodyInteractionScreen.pickSurface(boneName, x, y, callback)` 请求可见表面。坐标为 GUI 像素。返回 `true` 表示已排队，回调收到命中实体、模型 ID、模型目录、指定骨骼局部点和世界点；没有命中或骨骼不可用时收到 `null`。已有拾取请求或正在进行内置手势时返回 `false`，调用方可在下一帧重试。

`com.shiroha.mmdskin.api.BodyInteractionApi.register(id, listener)` 接收不可修改的 Java Map。同一 ID 重载时替换监听器，`unregister(id)` 取消监听。`contacts(npcUuid)` 在服务端线程返回进行中的接触。事件在服务端线程同步分发。发起者按实际连接确定，服务端检查视线、目标和四格距离，部位和数值由互动玩家的渲染客户端测量。

- `player` is the initiating player's UUID. `target` and the compatible `npc` field contain the touched entity's UUID, including the player's own UUID for self-touch. `model`, `material`, `bone` and `morph` are model-specific names. Unavailable names are empty.
- In 0.6.1 a contact emits an immediate `begin`, one `update` at each server tick end while held, and one `end`. All share the same server-issued `gestureId`. Samples arriving within one tick are coalesced. Losing the target or timing out ends the gesture with the last observation.
- `fresh` on an update means a new client sample arrived since the previous published event. A held sample retains its original `sampleTick` (server tick of receipt). Read `partChanged`, `previousMaterial` and `previousBone` for transitions. A snapshot read does not consume an update.
- For Shift (`stroke`), the initial point and latest cursor hit describe a path across the visible mesh. For Ctrl (`pull`), the renderer tracks the original triangle and barycentric point. In both cases `fromX/Y/Z` and `toX/Y/Z` are optional PMX model-space coordinates. Animation can also move the surface.
- For `adjust`, `fromWeight` and `weight` are the initial and latest evaluated morph weights. The endpoint is sampled from the model after evaluation. Other gestures carry zero weight placeholders.
- For `pull`, `pullX/Y/Z` report the Ctrl drag input in PMX model units. This displacement comes from the cursor rays at the original depth. `restX/Y/Z` and `materialIndex` identify the original surface when available.

Shift 每个客户端 tick 重新拾取鼠标下的表面。跨材质或骨骼沿用同一手势 ID，移出模型结束接触，再次命中会开始新手势。Ctrl 保持原抓点，Alt 保持原形态键。服务端在每个仍接触的 tick 发出 update，渲染较慢时可用 fresh 区分沿用样本。脚本可在 begin 时响应，end 时清理。

## KubeJS 示例 / Example

在 `kubejs/server_scripts` 下的脚本可以订阅结束事件，例如记录帽子或衣袖的实际位移。相同 ID 的注册可以随脚本重新加载。

```js
const Body = Java.loadClass('com.shiroha.mmdskin.api.BodyInteractionApi')
Body.register('example:pmx-contact', fact => {
  if (String(fact.get('phase')) !== 'end') return
  var get = key => fact.get(key)
  var part = String(get('material') || get('bone') || get('morph'))
  var line = get('player') + ' ' + get('gesture') + ' ' + part + ' on ' + get('npc')
  if (String(get('gesture')) === 'adjust') {
    line += ' ' + get('morph') + ' ' + get('fromWeight') + ' -> ' + get('weight')
  } else if (fact.containsKey('fromX')) {
    var xyz = prefix => ['X', 'Y', 'Z'].map(axis => Number(get(prefix + axis)))
    var from = xyz('from'), to = xyz('to')
    if (from.some((v, i) => v !== to[i])) line += ' (' + from + ') -> (' + to + ')'
  }
  console.info(line)
})
```

ReSt's optional CreatureChat integration is a KubeJS server script, `cchat_pmx_touch_urge.js`. It projects current material, bone, morph and measured changes through a CreatureChat perception observer. The script applies urge at contact start. Edit it and run `/reload` to change the wording or weights. A subscriber can call `Body.contacts(npcUuid)` on the server thread to read active contacts.

在归家之梦中，KubeJS 脚本负责将此接口接入 CreatureChat。脚本可以读取同一手势的材质、骨骼、形态键、表面点和权重。开始时结算一次，持续触摸和松手更新事实。修改脚本后执行 `/reload`，上一次未结束的手势会被丢弃。

## 衣物形态键切换 / Clothing morph transitions

`com.shiroha.mmdskin.api.BodyMorphTransitionApi` 在服务端线程处理已注册的模型规则。每条规则使用精确模型 ID。材质和骨骼参数接受正则表达式，匹配完整名称。

- `registerPull(id, model, materialPattern, bonePattern, direction, distance, morph, requiresMorph, requiresRaisedArm)` 在正常松手时判断拉动。方向 `1` 表示向上，`-1` 表示向下，距离为 PMX 模型单位。满足前置条件时将指定形态键设为 `1`。没有前置形态键时传空字符串。
- `registerAdjust(id, model, morph, threshold)` 把正常松手时超过阈值的 Alt 调整提交至权重 `1`。后续 Ctrl 规则可用该形态键作为前置条件。
- `registerArm(id, model, materialPattern, bonePattern, distance, upper, elbow, wrist)` 为匹配的 Ctrl 手势启用手臂 IK。向上拉到阈值并松手后，同一操作玩家可在十秒内继续拉外衣。外衣切换、退出交互和失去接触权限都会结束举臂姿态。
- 同一规则 ID 可在脚本重载时覆盖，`unregisterRule(id)` 取消注册。完成的权重按实体和模型保存，并同步给观察者。

`register(id, listener)` 订阅成功提交事件，`unregister(id)` 取消监听。事件提供 `player`、`target`、`model`、`ruleId`、`morph`、`fromWeight`、`weight`、`gestureId`、`transitionId`、`gesture`、`material` 和 `bone`。取消、超时和重复切换只结束接触。发物品等脚本行为应监听成功提交事件。

服务端验证操作玩家、距离、目标、当前模型和规则的前置状态。抓取位置、位移和 Alt 权重由操作客户端采集，仍沿用身体互动事件的几何数据来源。
