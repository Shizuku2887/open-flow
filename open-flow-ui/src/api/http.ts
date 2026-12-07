import { config } from '@/config'
import axios from 'axios'

export const http = axios.create({
  baseURL: config.apiBaseUrl,
  timeout: 10000,
  withCredentials: true,
})