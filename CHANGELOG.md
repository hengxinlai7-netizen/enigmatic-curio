# 更新日志

神秘遗物系饰品增强（enigmaticcurio）版本变更记录。

---

## 1.1.22

> 产物：`enigmaticcurio-1.1.22.jar`
> SHA-256：`FB6E77C2BE2FA43169D197AC09B2B377404DBCC51AAA5ECF0415235AED8D0970`

### 血战沙场之证：废弃假血条，改为单纯禁疗

- **移除假血条/压血方案**：不再压缩真实生命值、不再使用 `bloodbath_fake` / 复活宽限 / 伤害接管 / 强制死亡；删除 `BloodbathConfig`（`enigmaticcurio-bloodbath.toml`）、`BloodbathDamage`、`BloodbathPlayerHealthAccess` 与 `BloodbathPlayerHealthMixin`。
- **只禁止回血**：佩戴且开启时，`LivingHealEvent` 取消所有走 `heal()` 的治疗（自然恢复、再生/瞬间治疗效果、金苹果等）；直接 `setHealth(更高值)` 与直接写 `SynchedEntityData` 血量（含 force 重载）同样被 Mixin 拦截。**只拦截向上的写入**：扣血、死亡、出生/复活写入照常放行。
- **tick 禁疗锚点**：记录允许的最高生命值；受伤会永久降低锚点，绕过事件/Mixin 的其它回血路径会在下一 tick 被压回锚点（以前每 20 tick 检查一次，现在每 tick 兜底）。吸收（金心）不受影响。
- **不再干预死亡/复活流程**：无 `killLocked`、无死亡事件取消或复活血量重写；死亡克隆/复活后锚点清空，下一 tick 按复活后的生命值重新锚定；死亡/濒死状态（生命 ≤ 0）不拦截写入。
- **旧存档迁移**：检测到旧假血条 NBT（`bloodbath_fake` 等）时清理旧键，并把被压低的真实生命一次性恢复到最大生命；旧 `config/enigmaticcurio-bloodbath.toml` 不再使用，可删除。
- 保留 `bloodbathEnabled` 总开关与 Ctrl+左键 单件开关；`bloodbathLockValue`、`mode`/`fixedValue`/`percent` 配置项移除。

---

## 1.1.21

> 产物：`enigmaticcurio-1.1.21.jar`
> SHA-256：`179AFA394307E6976DAB26246FF61FE0CF38CE4794562A4D48E26C879344032B`

### 经验卷轴与书袋同步

- 经验卷轴同时夹限 Forge XP 事件和扩展 `ExperienceHelper.addPlayerXP` 路径，保留扣经验行为，并修复 Curios 动态槽位遍历与已有溢出数据。
- 古旧书袋效果改为玩家专属 S2C 快照，不再将 HUD 状态写进物品 NBT；网络包限制条目数与单行长度。

### 饰品边界修复

- 血战重新启用时恢复已保存的假血，不再重置为满值。
- 锻造者宝石在普通铁砧合并时遵守所选升级上限；磁吸范围配置支持实时重载。
- 冒险者徽章只在死亡事件未取消时转化；无足够数量的神化镶嵌符文时不再阻止镶嵌。
- 暴食锁改为每个服务端玩家刻校正；复苏之叶保留创造、旁观与其他可识别来源提供的飞行。
- 万钧之护总开关关闭时不再压制扩展附加行为；物品说明明确已排队的共享目标电荷仍可能击中。

---

## 1.1.20

> 产物：`enigmaticcurio-1.1.20.jar`
> SHA-256：`51AE0C5654348234E16A8E5D8E91A521AF096FCF3AF0CA43D6DBB54E702E7BE3`

### 复苏之叶：飞行开关重做

- 开关关闭时不再硬清飞行，改为让扩展按自己的倒计时结束叶子飞行。
- 只回收**本处理器授予**的叶子飞行记录；若飞行护符等其它来源仍提供创造飞行属性（AttributesLib），放弃回收，保留共享飞行状态与能力同步。
- 飞行字段写入由 `@Redirect` 接管，回收前先检查创造飞行属性。
- 新增 `RevivalLeafSelfTest`：真实玩家 + 能力注入验证开关、共享飞行与回收条件。

---

## 1.1.18 / 1.1.19

### 锻造者宝石升级上限可选

- 新增 `forgerGemCreativeMax`（默认 `true`）：取「环境实际上限」= 原版 `Enchantment#getMaxLevel()` 与神化 `EnchHooks#getMaxLevel()` 取大，即铁砧/创造栏/JEI 显示的那个值。
- 关闭后只用原版上限。
- 逻辑抽到纯函数 `ForgerGemMax`，配套 `ForgerGemSelfTest`（6 项断言 + 接线检查）。

### 失落引擎：只拦佩戴者自己的闪电

- 只取消佩戴者自身受到的闪电伤害，**不拦截雷电实体**，避免干扰附近玩家的引雷、转化与其它雷击机制。
- `LivingDamageEvent` HIGHEST 再兜一层，防止有别的路径绕开。
- 拦截日志 3 秒节流，不受 `debugLog` 门控。

### 万钧之护：每击日志默认静默

- `[万钧之护] 全伤加成` 从 `infoAlways` 改为 `debugLog` 门控，正式版不再逐击刷屏。

### 血战：同步路径简化

- 每 tick 的假血同步改为「事件驱动 + 20 tick 兜底」，去掉逐 tick 饰品扫描。
- 伤害分配只保留必要分支。
- 新增 `BloodbathSelfTest`：真实 FakePlayer + Curios 能力 + 各血量写入通道回归。

### 其它

- 可选 Mixin 注解规范化：`AddonMining` / `AddonPunishedState` / `AncientReforge` / `AugmentingSigil` 改为 `value =` 形式，消除注解处理器告警。
- 书袋 HUD、附魔横扫、末影箱相关小修。

---

## 1.1.17

### 血战沙场之证：压血双模式

- 新增独立配置 `config/enigmaticcurio-bloodbath.toml`：
  ```toml
  [health]
  mode = "fixed"        # fixed | percent
  fixedValue = 1.0      # 固定模式：点生命
  percent = 10.0        # 百分比模式：最大生命百分比
  ```
- 固定模式不受最大生命变化影响，但会被夹到当前最大生命以内；百分比模式按当前最大生命实时换算，结果夹在 0.5 ~ 最大生命。
- 旧 `bloodbathLockValue` 保留兼容：新 `fixedValue` 仍为默认 1.0 且旧值被改过时沿用旧值。

### 复活保护

- 宽限改为 **20 tick**，以游戏刻截止值判定（`bloodbath_grace_until`），不再依赖 `tickCount < 100`。
- 宽限内伤害与治疗都放行，玩家以满血落地；宽限结束立刻压回假血值。
- 致死时不再对尸体写正血，只重置假血 NBT。

### 治疗与写血拦截

- 三层：`LivingHealEvent` 取消；`LivingEntity#setHealth` 拦截外部写入；`SynchedEntityData#set`（含 `force` 两参/三参）覆盖数据级回血。
- 内部同步走 Player 类内桥方法（`enigmaticcurio$writeBloodbathHealth`），带线程内深度标记，避免自拦，也避开按调用类判断的防御模组。
- 金心（absorption）不受影响：吸收先扣、假血后扣。

### 其它

- 万钧之护总开关 `scaleEnabled` 默认改为 `false`。
- `Superposition` 缓存反射 `Method`，不再每次事件 `Class.forName`。
- 自检：`BloodbathSelfTest` 在隔离专用服 **37 PASS / 0 FAIL**（含觉醒扣材料、治疗溢出、10 tick 叠层边界、20 层上限、能量秒上限、换装清理、复活血量与 Clone 冷却保留）。

---

## 1.1.11 – 1.1.16

该区间未建立独立版本记录；发布时未附说明，改动已并入 1.1.17 及之后的条目。

---

## 1.1.10

- 修复「戴七咒之戒时无法佩戴救赎之戒」：`canEquip` 在佩戴瞬间调用，旧判据 `wearingBoth` 恒为假；改为「身上带着七咒之戒」。
- 同步 `enigmatic-enhance 4.10.0`：两戒同戴时抑制扩展的「惩罚态」，避免 ModernUI 下光照贴图覆盖导致文字消失/纹理发黑。

---

## 1.1.9

- 前置收窄为「神秘遗物 + Curios」强制依赖，其余可选。
- 移除 rs_integration 联动（JEI 库存同步包空堆栈导致客户端掉线交由上游处理）。
- Mixin 配置拆分：主配置只留 5 个，扩展/神化/古物重铸共 12 个移入 optional 配置。
- 修正日志占位符（`{}` 与 `%s` 混用）。
- 修复「万钧之护」雷击开关失效：落雷时再核一次开关并清电荷，另加不依赖 mixin 的兜底。
- 古旧书袋效果显示重构：`BookEffects` 注册表、遍历全部槽位、5 项显示优化、`-Denigmaticcurio.selftest=bag` 自检。
