# PMX 身体互动 / PMX body interaction

在客户端瞄准四格内可见、已经加载 PMX 的 NPC，按 F8 打开。Shift＋左键抚摸，Ctrl＋左键拉动，Alt＋左键按拖动方向调整形态键。松开后衣物交回物理，形态键保留在当前模型实例。按 Esc 关闭。客户端模组也可以在游戏线程调用 `BodyInteractionScreen.open(UUID)`，返回是否成功。

Aim at a visible mob with a loaded PMX within four blocks and press F8. Shift + left mouse strokes, Ctrl + left mouse pulls, and Alt + left mouse pinches to adjust a morph. Releasing a pull hands the cloth back to physics. A morph adjustment stays with the current model instance.

## 服务端事件 / Server events

`com.shiroha.mmdskin.api.BodyInteractionApi.register(id, listener)` 接收不可修改的 Java Map。同一 ID 重载时替换监听器，`unregister(id)` 取消监听。`contacts(npcUuid)` 在服务端线程返回进行中的接触。事件在服务端线程同步分发。发起者按实际连接确定，服务端检查视线、目标和四格距离，部位和数值由互动玩家的渲染客户端测量。

- `player`, `npc` are UUID strings. `model`, `material`, `bone` and `morph` are model-specific names. Unavailable names are empty.
- `gesture` is `stroke`, `pull` or `adjust`. One gesture produces `begin`, periodic `update` (normally every five client ticks), then `end`. Losing the target or timing out ends the gesture with the last observation.
- For a surface contact, `fromX/Y/Z` and `toX/Y/Z` are PMX model-space coordinates. The renderer follows the same barycentric point of the same visible triangle on the skinned mesh. The endpoint is its last rendered sample, including animation and cloth movement. A coordinate change during contact alone does not identify its cause. Compare endpoints before describing movement. A contact can omit both endpoints.
- For `adjust`, `fromWeight` and `weight` are the initial and latest evaluated morph weights. The endpoint is sampled from the model after evaluation. Other gestures carry zero weight placeholders.

坐标属于点击的表面点，单位为 PMX 模型单位。NPC 在世界里走动或玩家转动相机不会直接改变这组坐标。动作和物理都可能让点移动。形态键的起止权重相等时，只能确认发生了接触或手势。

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

ReSt's optional CreatureChat integration is a KubeJS server script, `cchat_pmx_touch_urge.js`. It subscribes to this API, projects material, bone, morph and measured changes through a CreatureChat perception observer, and records the completed gesture once. Edit the script and run `/reload` to change the wording or weights. A subscriber that needs the currently held contacts can call `Body.contacts(npcUuid)` on the server thread.

在归家之梦中，KubeJS 脚本负责将此接口接入 CreatureChat。脚本可以读取同一手势的材质、骨骼、形态键、表面点和权重。持续触摸期间只更新观测，松手才结算。修改脚本后执行 `/reload`，上一次未结束的手势会被丢弃。
