import { defineNuxtConfig } from 'nuxt/config'
import { version } from './package.json'

export default defineNuxtConfig({
  modules: [
    '@nuxt/eslint',
    '@nuxt/ui',
    '@vueuse/nuxt',
    'nuxt-auth-utils',
    '@nuxtjs/tailwindcss',
    '@pinia/nuxt',
    'pinia-plugin-persistedstate/nuxt',
    '@nuxt/fonts',
    '@nuxt/a11y'
  ],
  ssr: true,

  devtools: {
    enabled: process.env.NODE_ENV === 'development'
  },

  css: ['~/assets/css/main.css'],

  runtimeConfig: {
    collaborationSecret: process.env.NUXT_COLLABORATION_SECRET || 'larex-collaboration-dev-secret',
    notificationBridgeSecret: process.env.NUXT_NOTIFICATION_BRIDGE_SECRET || 'larex-notification-bridge-dev-secret',
    notificationBridgeMaxSkewMs: Number(process.env.NUXT_NOTIFICATION_BRIDGE_MAX_SKEW_MS || 60000),
    notificationBridgeRequirePrivateIp: process.env.NUXT_NOTIFICATION_BRIDGE_REQUIRE_PRIVATE_IP !== 'false',
    notificationBridgeAllowedIps: process.env.NUXT_NOTIFICATION_BRIDGE_ALLOWED_IPS || '',
    oauth: {
      keycloak: {
        serverUrl: 'http://keycloak.localhost',
        serverUrlInternal: 'http://keycloak.localhost',
        realm: 'larex-dev',
        clientId: 'larex-frontend',
        clientSecret: 'PLEASE_CHANGE_IN_PRODUCTION',
        redirectURL: 'http://larex.localhost/auth/keycloak'
      }
    },
    apiBaseInternal: process.env.NUXT_API_BASE_INTERNAL || 'http://app:8080/api/v1',
    public: {
      appVersion: process.env.NUXT_PUBLIC_APP_VERSION || version,
      instanceName: 'LAREX Local',
      documentationUrl: 'https://docs.larex.kallimachos.de'
    }
  },

  routeRules: {
    '/**': {
      headers: {
        'X-Content-Type-Options': 'nosniff',
        'X-Frame-Options': 'SAMEORIGIN',
        'Content-Security-Policy': 'frame-ancestors \'self\'; base-uri \'self\'; object-src \'none\'; script-src-attr \'none\'',
        'Referrer-Policy': 'strict-origin-when-cross-origin'
      }
    },
    '/api/**': {
      headers: {
        'Content-Security-Policy': 'default-src \'none\'; base-uri \'none\'; form-action \'none\'; frame-ancestors \'none\''
      }
    },
    '/editor': {
      ssr: false
    }
  },

  compatibilityDate: '2024-07-11',

  nitro: {
    experimental: {
      websocket: true
    }
  },

  vite: {
    server: {
      allowedHosts: ['frontend'],
      ws: {
        port: 3000
      }
    },
    optimizeDeps: {
      include: [
        '@codemirror/commands',
        '@codemirror/lang-xml',
        '@codemirror/lang-yaml',
        '@codemirror/language',
        '@codemirror/lint',
        '@codemirror/search',
        '@codemirror/state',
        '@codemirror/view',
        '@internationalized/date',
        '@lezer/highlight',
        '@lucasmarkes/hairline',
        '@maxnth/gestalt',
        '@prettier/plugin-xml',
        '@tanstack/vue-virtual',
        '@vue/devtools-core',
        '@vue-flow/background',
        '@vue-flow/controls',
        '@vue-flow/core',
        '@vueuse/integrations/useSortable',
        'codemirror',
        'd3-polygon',
        'date-fns',
        'diff-match-patch', // CJS
        'dockview-vue',
        'driver.js',
        'earcut',
        'jsts/org/locationtech/jts/geom/Coordinate.js',
        'jsts/org/locationtech/jts/geom/GeometryFactory.js',
        'jsts/org/locationtech/jts/operation/valid/IsValidOp.js',
        'jsts/org/locationtech/jts/simplify/TopologyPreservingSimplifier.js',
        'martinez-polygon-clipping',
        'prettier/standalone',
        'rbush',
        'reka-ui',
        'vue-draggable-plus',
        'yaml',
        'zod'
      ]
    }
  },

  a11y: {
    logIssues: false
  },

  eslint: {
    config: {
      stylistic: {
        commaDangle: 'never',
        braceStyle: '1tbs'
      }
    }
  }
})
