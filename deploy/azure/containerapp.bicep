param location string = resourceGroup().location
param appName string = 'telco-billing-engine'
param containerImage string = 'ghcr.io/rizgarozan/telco-billing-engine:latest'
@secure()
param dbUrl string
@secure()
param dbUser string
@secure()
param dbPassword string
param kafkaBootstrapServers string = ''

resource logAnalytics 'Microsoft.OperationalInsights/workspaces@2023-09-01' = {
  name: '${appName}-logs'
  location: location
  properties: {
    sku: {
      name: 'PerGB2018'
    }
    retentionInDays: 30
  }
}

resource managedEnv 'Microsoft.App/managedEnvironments@2024-03-01' = {
  name: '${appName}-env'
  location: location
  properties: {
    appLogsConfiguration: {
      destination: 'log-analytics'
      logAnalyticsConfiguration: {
        customerId: logAnalytics.properties.customerId
        sharedKey: logAnalytics.listKeys().primarySharedKey
      }
    }
  }
}

resource billingApp 'Microsoft.App/containerApps@2024-03-01' = {
  name: appName
  location: location
  identity: {
    type: 'SystemAssigned'
  }
  properties: {
    managedEnvironmentId: managedEnv.id
    configuration: {
      ingress: {
        external: true
        targetPort: 8080
        transport: 'http'
      }
      secrets: [
        { name: 'db-url', value: dbUrl }
        { name: 'db-user', value: dbUser }
        { name: 'db-pass', value: dbPassword }
      ]
    }
    template: {
      containers: [
        {
          name: 'billing-engine'
          image: containerImage
          resources: {
            cpu: json('0.5')
            memory: '1Gi'
          }
          env: [
            { name: 'DB_URL', secretRef: 'db-url' }
            { name: 'DB_USER', secretRef: 'db-user' }
            { name: 'DB_PASS', secretRef: 'db-pass' }
            { name: 'KAFKA_BOOTSTRAP_SERVERS', value: kafkaBootstrapServers }
            { name: 'BILLING_KAFKA_ENABLED', value: empty(kafkaBootstrapServers) ? 'false' : 'true' }
            { name: 'BILLING_OUTBOX_RELAY_ENABLED', value: empty(kafkaBootstrapServers) ? 'false' : 'true' }
          ]
          probes: [
            {
              type: 'Liveness'
              httpGet: {
                path: '/actuator/health/liveness'
                port: 8080
              }
              periodSeconds: 10
            }
            {
              type: 'Readiness'
              httpGet: {
                path: '/actuator/health/readiness'
                port: 8080
              }
              periodSeconds: 5
            }
          ]
        }
      ]
      scale: {
        minReplicas: 1
        maxReplicas: 8
        rules: [
          {
            name: 'http-concurrency'
            http: {
              metadata: {
                concurrentRequests: '50'
              }
            }
          }
        ]
      }
    }
  }
}

output fqdn string = billingApp.properties.configuration.ingress.fqdn
