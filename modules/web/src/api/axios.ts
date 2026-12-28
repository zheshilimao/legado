import axios from 'axios'

localStorage.removeItem('remoteUrl')

const ajax = axios.create({ baseURL: location.origin, timeout: 120_000 })

ajax.interceptors.request.use(config => {
  const url = new URL(ajax.getUri(config), location.origin)
  if (url.origin !== location.origin) throw new Error('请直接打开目标设备的 Web 服务')
  return config
})

export default ajax
