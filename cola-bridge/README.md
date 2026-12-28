# Cola Music fnOS Bridge (`cola-bridge`)

超轻量级个人音乐搜刮与下载桥接服务（常驻内存约 **40–60 MB**），专为 **飞牛 fnOS + qBittorrent + Navidrome / fn 音乐** 设计，配合 **Cola Music** Android 客户端实现：

1. **曲库优先**：Cola Music 先搜你的 Navidrome 曲库，自动选出最高音质（Hi-Res / FLAC / DSD）直接播放。
2. **PT 搜歌补全**：曲库未命中或只有低音质时，通过 fnOS 上的 `cola-bridge` 搜索 **DIC Music / M-Team / 52PT / 1PTBA**，并按音质自动排序（优先 24-bit / 16-bit 分轨 FLAC）。
3. **安全用券 & 默认目录下载**：
   - **DIC Music**：自动检查免费状态、优惠券余额与体积上限，安全附加 `usetoken=1`，且默认只挑每个专辑组的最高音质版本。
   - **M-Team / 52PT / 1PTBA**：直接拉取种子并推送给 fnOS 的 **qBittorrent**，默认保存到 qBittorrent 的**默认下载目录**（并打上 `cola-music` 标签便于追踪，不影响做种）。
4. **自动扫库即点即播**：下载完成后自动触发 **Navidrome `startScan`**，并在入库后将歌曲/专辑 ID 回传给 Cola Music，点击即可直接播放。

---

## 快速部署（飞牛 fnOS Docker）

```bash
cd cola-bridge
cp .env.example .env
# 编辑 .env，填入 BRIDGE_API_KEY、qBittorrent、Navidrome 与你的 PT 站点 API Key / Cookie
nano .env

docker compose up -d --build
```

验证服务健康：

```bash
curl http://127.0.0.1:8765/health
```

然后在 **Cola Music** App 中打开：
`设置 → fnOS 云端搜歌与下载`，填入：
- **Bridge 地址**：`http://<你的fnOS局域网或Tailscale地址>:8765`
- **Bridge API Key**：与 `.env` 中 `BRIDGE_API_KEY` 一致
- 点击 **测试连接**，即可看到 qBittorrent、Navidrome 以及 DIC（含剩余优惠券数）、M-Team、52PT、1PTBA 的在线状态。

## 凭据安全说明

- 所有 PT Cookie / API Key / Passkey 仅保存在你的 fnOS 本地 `.env` 中，**永远不会离开你的 NAS**，也不会存入手机端。
- 手机端仅通过 `X-Bridge-Key` 与你自己的 fnOS 通信，所有 PT 请求均从你家庭宽带/NAS 出口发出，避免移动网络异地 IP 触发 PT 风控。
