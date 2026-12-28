# PMX 身体互动 / PMX body interaction

中键打开附近可见且在交互距离内的 PMX 模型，支持自己、其他玩家、盔甲架和 NPC。瞄准方块或普通实体时仍执行原版选取。界面内中键平移、右键环绕、Esc 关闭。Shift＋左键滑过表面，Ctrl＋左键拉动衣物，Alt＋左键捏拧，Tab＋左键调整形态键。客户端也可在游戏线程调用 `BodyInteractionScreen.open(UUID)` 指定初始焦点。

Press middle mouse to interact with a reachable PMX model. Middle-drag pans, right-drag orbits, and Esc closes the screen. Shift-drag strokes the surface, Ctrl-drag pulls cloth, Alt-drag pinches, and Tab-drag edits shape keys.

## 形态键编辑 / Shape key editing

按住 Tab 时，形态键中心的光点约两秒后淡出，悬停显示名称。单个候选上下拖动增减权重。多个候选按每页六项排列，已提交的非零键置顶，按下时固定顺序。每个扇区显示百分比，进度弧沿整个扇区从内圈向外圈扩展，底色由蓝变黄。内圈对应 0%，外圈对应 100%，转向可切换选择，滚轮翻页会清除预览。点击后未拖动不会修改数值。Ctrl＋Z 和 Ctrl＋Y 在当前界面撤销和重做已确认的编辑。

互动、蒙皮控制面板和舞台使用同一组手动权重。界面读取已保存的值，眨眼、表情播放和临时预览不参与置顶。拖动中只预览，松手后提交。普通手动键归零时恢复动画驱动。

- 无 MmdSkin 服务端时，本人按原模型配置保存，其他本地实体按模型和 UUID 分开保存。客户端脚本可用 `BodyInteractionApi.isClientOnly()` 判断连接是否需要互动握手。仅在本地替换且无服务端绑定的生物也使用本地配置。
- 双端支持 `morph_edit_v1` 时，客户端按目标 UUID、服务端模型名和原值请求修改，服务端检查目标、可达性、操作守卫、组合依赖和部位规则。由服务端持久化并通过 `body_morphs_v6` 广播。初次握手会停用本地覆盖，不上传本地旧值。已有互动协议但缺少编辑协议的服务器只读。
- 双端支持 `body_preview_v1` 时，中键界面的普通 Tab 形态键、Ctrl 拉扯、Alt 捏拧和 Shift 滑动会向目标玩家与正在追踪目标的客户端同步。操作者立即看到本地反馈。服务端持续检查目标实例、生效模型、距离、视线和脚本授权，物理预览还须匹配已接纳的接触手势。表面几何由发起端采样。穿脱等规则键仍由原有松手逻辑结算。
- 同一形态键由先通过校验的人占用，不同键可同时调整。拉扯使用独立槽位，同一模型的捏拧和滑动各限一人。更新每两 tick 合并一次，静止每八 tick 续期，超过二十 tick 未收到更新时释放。预览只影响画面，松手后按正式快照显示。缺少预览通道时沿用原有松手同步。
- 服务端拒绝、五秒内未确认、切换模型或断线时，本地不保存待确认的编辑。批量重置整批校验，超长时可先按名称或部位筛选。穿脱、姿态与物品规则仍按服务器配置执行。面板不会合成一次表面接触。

The interaction screen, skin editor and stage share committed weights. Client-only sessions persist them locally. For synchronized subjects the server validates and saves the change, then broadcasts the authoritative snapshot. Both ends need the editing channel. Older interaction servers are read-only.

With the optional body_preview_v1 channel, the target player and tracking clients also see live shape-key, grab, pinch and stroke previews. The server checks reach, model and permissions throughout each gesture. Only the normal release path commits changes.

## 服务端事件 / Server events

客户端互动界面扩展可调用当前 `BodyInteractionScreen.pickSurface(boneName, x, y, callback)` 请求可见表面。坐标为 GUI 像素。返回 `true` 表示已排队，回调收到命中实体、模型 ID、模型目录、指定骨骼局部点和世界点；没有命中或骨骼不可用时收到 `null`。已有拾取请求或正在进行内置手势时返回 `false`，调用方可在下一帧重试。

客户端 `EntityBoneAttachmentApi` 挂点查询会先尝试骨骼原名，再尝试同一关节的别名。详见[骨骼挂点 API](player-bone-attachment-api.md)。

`com.shiroha.mmdskin.api.BodyInteractionApi.register(id, listener)` 接收不可修改的 Java Map。同一 ID 重载时替换监听器，`unregister(id)` 取消监听。`contacts(npcUuid)` 在服务端线程返回进行中的接触。事件在服务端线程同步分发。发起者按实际连接确定，服务端检查视线、目标和交互距离，部位和数值由互动玩家的渲染客户端测量。

- `player` is the initiating player's UUID. `target` and the compatible `npc` field contain the touched entity's UUID, including the player's own UUID for self-touch. `model`, `material`, `bone` and `morph` are model-specific names. Unavailable names are empty.
- In 0.6.1 a contact emits an immediate `begin`, one `update` at each server tick end while held, and one `end`. All share the same server-issued `gestureId`. Samples arriving within one tick are coalesced. Losing the target or timing out ends the gesture with the last observation.
- `fresh` on an update means a new client sample arrived since the previous published event. A held sample retains its original `sampleTick` (server tick of receipt). Read `partChanged`, `previousMaterial` and `previousBone` for transitions. A snapshot read does not consume an update.
- For Shift (`stroke`), the initial point and latest cursor hit describe a path across the visible mesh. For Ctrl (`pull`), the renderer tracks the original triangle and barycentric point. In both cases `fromX/Y/Z` and `toX/Y/Z` are optional PMX model-space coordinates. Animation can also move the surface.
- For `adjust`, `fromWeight` is the previously committed value and `weight` is the requested weight. A surface edit emits `begin` and `end` on release. The final weight may be changed by a profile.
- For `pull`, `pullX/Y/Z` report the Ctrl drag in resting PMX axes and model units. The displacement comes from the cursor rays at the original depth, then is rotated back from the current pose. `restX/Y/Z` and `materialIndex` identify the original surface when available.

Shift 每个客户端 tick 重新拾取鼠标下的表面。跨材质或骨骼沿用同一手势 ID，移出模型结束接触，再次命中会开始新手势。Ctrl 保持原抓点。持续接触时服务端逐 tick 发出 update，渲染较慢时可用 fresh 区分沿用样本。Tab 调整在松手时一次上报。脚本可在 begin 时响应，end 时清理。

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

## 模型部位与形态键切换 / Model part and morph transitions

服务端数据包的 `data/<命名空间>/mmd_body_profiles/<名称>.json` 定义部位和操作。Forge 和 Fabric 在进服及 `/reload` 时加载。配置可列出多个共用命名和坐标约定的 PMX。材质、骨骼和形态键使用各模型实际的名称，服务端需要能读到目标当前绑定或同步的模型 ID。

```json
{
  "models": ["Model A", "Model B"],
  "parts": {
    "clasp": { "material": "Metal|Clasp.*", "bone": "Neck" }
  },
  "transitions": [
    {
      "id": "example:loosen_clasp",
      "gesture": "alt",
      "part": "clasp",
      "input_morph": "ClaspLoosen",
      "threshold": 0.65,
      "set_morph": { "name": "ClaspLoosen" }
    },
    {
      "id": "example:remove_clasp",
      "gesture": "ctrl",
      "part": "clasp",
      "direction": [1, 0, -1],
      "threshold": 2,
      "requires_morphs": { "ClaspLoosen": 1 },
      "set_morph": { "name": "ClaspHidden", "from": 0, "to": 1 }
    }
  ]
}
```

- `parts` 可按完整材质名或骨骼名正则、`material_index`、`rest_min` 和 `rest_max` 匹配 PMX 表面。组合多个条件时须同时满足。坐标范围使用静止模型空间。
- Ctrl 把游标拖动投影到归一化的 `direction`，距离使用 PMX 模型单位。`direction` 按静止模型编写，运行时提示方向和保持姿态跟随当前身体根骨的旋转。保留原数据包字段 `gesture: "alt"` 的 Tab 规则用形态键权重判断，可用 `at_most: true` 改为从高权重向低权重判定。该规则可省略部位。
- `set_morph` 支持 `0..1` 的起止权重，默认 `0 → 1`。`requires_morphs` 设置最低权重，`max_morphs` 设置最高权重。条件读取服务端已提交的状态，可用于限制有遮挡关系的穿戴顺序。各配置按资源 ID 排序，同一配置按数组顺序检查。
- Ctrl 也可使用 `hold_pose: {"root":"UpperArm","middle":"Elbow","tip":"Wrist","ticks":200}` 作为结果。三个骨骼必须组成同一条链。正常松手后各条手臂链独立保持到期，拖动另一条链时可以同时保持前一条。`requires_any_pose` 要求当前玩家保持其中一个姿态，`requires_all_poses` 要求同时保持全部姿态。两种条件都引用同一配置内的姿态规则 ID，后一步完成时解除参与的保持姿态。
- Ctrl 规则可用 `guide_label` 为互动点指定显示名称。已获得权限且处于起始状态的部件在前置条件未完成时显示琥珀色提示点，悬停会指出还需要的操作。处理完前置形态键后，按住 Ctrl 悬停在该部件上，才会在缺失姿态的 `hold_pose.tip` 骨骼处显示蓝色方向箭头。抓取仍以姿态规则配置的表面为准。
- `gesture: "item_use"` 使用 `part` 指定可接受物品的部位，用 `item` 指定物品注册 ID。可通过 `set_morph: {"name":"ClaspHidden","from":1,"to":0}` 恢复已隐藏的部件。交互模组可在服务端线程调用 `BodyMorphTransitionApi.useItem`，传入玩家、目标、模型、选中槽位和采样表面。服务端只在切换成功时扣除一件物品。
- `BodyInteractionApi.registerServerItemUseGuard(id, guard)` 可为同一个脚本 ID 给物品穿戴设置单独的准入条件。该检查仍收到操作人和目标 UUID，其他脚本的限制继续生效。未登记单独条件的脚本沿用普通接触守卫。卸载脚本时调用 `unregisterServerItemUseGuard(id)`。
- `BodyInteractionApi.registerServerHeldPoseGuard(id, guard)` 给同一脚本 ID 的松手姿态设置单独的授权。签名为 `(playerUuid, targetUuid) -> boolean`，在提交、保持及检查姿态前置条件时调用。拖动期间继续使用普通接触守卫。脚本卸载时调用 `unregisterServerHeldPoseGuard(id)`。
- 物品规则可指定 `refit_ticks`（1～40 个游戏刻）。成功穿回后，模型按当前动画姿态复位，在该时间窗内暂停布料模拟和防穿模修正，结束后从当前姿态重新开始计算。
- 睡眠和爬行姿态按实际表面点验证距离和可见性。脚本控制的躺卧姿态可调用 `BodyMorphTransitionApi.useItem` 的末尾带 `scriptedProne` 参数的重载，由服务端脚本依据自身状态传入 `true`。所有调用仍检查当前模型、手持物品、规则和方块遮挡。
- NPC 的睡眠动画按服务端入睡时刻播放。配置顶层的 `phased_default_sleep: true` 使用内置 `sleep.vmd` 的平躺、翻身和侧卧时间段。翻身期间暂停部位互动，前 8 个动画帧内将手臂逐步交回动画，侧卧稳定后可继续互动。
- 睡姿用动画首帧的头、躯干和脚踝定位。原版床使用床垫碰撞面，Immersive Furniture 使用当前家具的睡姿标记。`sleepingPitch` 和 `sleepingTrans` 仍可用于单个模型的校准。进入或离开睡眠和爬行姿态后，布料物理经过 8 个游戏刻再从当前姿态恢复。
- 服务端提交的形态键按目标实体和模型保存。观察者使用相同内容的玩家 PMX 时，即使本地目录名不同，也会应用同一份状态。

脚本用 `com.shiroha.mmdskin.api.BodyMorphTransitionApi.register(id, listener)` 订阅成功提交事件。同一监听 ID 覆盖旧监听，`unregister(id)` 取消监听。事件提供 `player`、`target`、`model`、`profileId`、`part`、`ruleId`、`morph`、`fromWeight`、`weight`、`gestureId`、`transitionId`、`gesture`、`material` 和 `bone`。物品操作通过 `item` 提供物品 ID。取消、超时和相同状态的重复切换只结束接触。可按规则 ID 配置奖励或剧情动作。

服务端验证操作玩家、距离、目标、当前模型和规则的前置状态。数据包作者要为列出的模型确认相应形态键和骨骼确实存在。抓取位置、位移和 Tab 权重由操作客户端采集。

## 按玩家限制身体互动

在服务端线程调用 `BodyManipulationApi`。每条限制绑定操作玩家 UUID、目标 UUID 和模型 ID。KubeJS 可以在剧情、关系或装备条件改变时更新权限。

```js
const Body = Java.loadClass('com.shiroha.mmdskin.api.BodyManipulationApi')
const owner = 'example:outfit_permission'
Body.setAltAllowed(owner, player, npc, modelId, 'SleeveLoosen', false)
Body.setPullAllowed(owner, player, npc, modelId, 'example:outfit', 'sleeve', false)
Body.setRemovalAllowed(owner, player, npc, modelId, 'example:remove_sleeve', false)
```

- `setAltAllowed` 控制 Tab 调整权限，使用 PMX 形态键名称。组合键和翻转键会检查它们驱动的形态键。
- Ctrl 拉动使用数据包资源 ID 和其 `parts` 下的部位 ID。材质、骨骼与静止坐标条件沿用部位定义。Ctrl 拆卸使用 `transitions` 下的规则 ID。
- `false` 添加当前脚本的限制。传 `true` 移除该脚本的同一条限制。多个脚本限制同一操作时，全部解除才恢复。用 `clearOwner(server, owner)` 清除该脚本登记的限制。权限状态存于当前服务端进程。
- 受限的项目会从提示中移除。拖动途中撤权会取消当前尝试并恢复预览。允许拉动且限制拆卸时，玩家仍能拉动布料。撤权和取消都不会发出成功切换事件。

## Material hiding / 材质隐藏

`BodyMorphTransitionApi` exposes server-thread methods `setMaterialHidden(entity, model, material, hidden)`, `setMaterialsHidden(entity, model, updates)`, `getHiddenMaterials(entity, model)`, and `clearHiddenMaterials(entity, model)`. Names are limited to 128 characters and batches are atomic with a 64-material maximum. Hidden state persists with the entity and synchronizes to tracking clients using the `body_morphs_v6` channel. F8 material visibility remains a local preview and cannot reveal a server-hidden material.

Datapack transitions may use `set_materials: {"hide":["coat"],"show":["undershirt"]}` as an alternative to `set_morph` or `hold_pose`. `requires_hidden_materials` and `requires_visible_materials` list material prerequisites. Material transitions emit `hideMaterials`, `showMaterials`, and `materialAction` facts while retaining the existing `morph`, `fromWeight`, and `weight` fields.
