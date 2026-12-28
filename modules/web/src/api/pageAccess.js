// WebSocket must stay on the service socket at the next port and use the fixed protocol.
export const assertServiceSocket = (url, page) => {
  const secure = page.protocol === 'https:'
  const defaultPort = secure ? 443 : 80
  if (
    url.protocol !== (secure ? 'wss:' : 'ws:') ||
    url.hostname !== page.hostname ||
    Number(url.port || defaultPort) !== Number(page.port || defaultPort) + 1 ||
    url.username || url.password
  ) throw new Error('请直接打开目标设备的 Web 服务')
}

export const socketProtocols = () => ['legado']
