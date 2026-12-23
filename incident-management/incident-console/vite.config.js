import { defineConfig } from 'vite'

const proxy = {
  '^/api/alerts(?:/[a-z0-9-]+)*(?:\\?|$)': {
    target: 'http://127.0.0.1:8084',
    rewrite: path => path.slice('/api'.length),
  },
  '^/api/incidents(?:/[a-z0-9-]+)*(?:\\?|$)': {
    target: 'http://127.0.0.1:8085',
    rewrite: path => path.slice('/api'.length),
  },
}

const local = { host: '127.0.0.1', port: 5173, strictPort: true, proxy }

export default defineConfig({ server: local, preview: local })
