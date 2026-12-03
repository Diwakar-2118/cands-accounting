// CI + scheduled validation. Credentials come from the Jenkins credential store, never from the repository.
pipeline {
    agent any
    triggers { cron('H 7 * * *') }   // daily run for the previous business date – adjust to the C&S cut-off
    parameters {
        string(name: 'BUSINESS_DATE', defaultValue: '', description: 'yyyy-MM-dd; empty = yesterday')
        booleanParam(name: 'RUN_API_SUITE', defaultValue: true, description: 'Run the Rest Assured suite against PLATFORM_API_BASE_URL')
    }
    stages {
        stage('Frontend') {
            steps { dir('frontend') { sh 'npm ci && npm test && npm run build' } }
        }
        stage('Backend tests') {
            steps { dir('backend') { sh 'mvn -B -Pdemo verify' } }
            post { always { junit 'backend/target/surefire-reports/*.xml' } }
        }
        stage('API automation') {
            when { expression { params.RUN_API_SUITE } }
            environment {
                PLATFORM_API_BASE_URL = credentials('csa-platform-url')
                PLATFORM_ANALYST_USER = credentials('csa-analyst-user')
                PLATFORM_ANALYST_PASSWORD = credentials('csa-analyst-password')
                PLATFORM_VIEWER_USER = credentials('csa-viewer-user')
                PLATFORM_VIEWER_PASSWORD = credentials('csa-viewer-password')
                UAM_USERNAME = credentials('csa-uam-user')          // UAM login → Bearer token for later APIs
                UAM_PASSWORD = credentials('csa-uam-password')
                BUSINESS_DATE = "${params.BUSINESS_DATE}"
            }
            steps { dir('api-tests') { sh 'mvn -B test' } }
            post {
                always {
                    junit 'api-tests/target/surefire-reports/*.xml'
                    archiveArtifacts artifacts: 'api-tests/target/api-report/**', allowEmptyArchive: true
                }
            }
        }
    }
}
