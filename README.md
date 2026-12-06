# ShopEasy: Jenkins + ArgoCD + Kubernetes CI/CD Demo

A beginner-friendly, end-to-end CI/CD demo. A small e-commerce app (**ShopEasy**) goes from a `git push` to a running application on **Amazon EKS**, using **Jenkins** for CI and **ArgoCD** for GitOps-style CD.

At the end you add a *Flash Sale* banner and a new product, push the change, and watch it appear on the live site.

---

## What you will learn

- Install Jenkins on Ubuntu and connect a separate build agent
- Read and write a basic declarative `Jenkinsfile`
- Build, test and package a Java app with Maven
- Dockerize the app and push the image to AWS ECR
- Install ArgoCD on EKS and deploy an app from a Git repository
- Understand GitOps: **Git is the source of truth for what runs in the cluster**
- Understand whether Jenkins is required for ArgoCD

## How it works

```
Developer -> GitHub (shopeasy repo)
                |  webhook
                v
          Jenkins controller  --->  Jenkins agent (mvn build/test, docker build)
                                          |
                                          v
                                      AWS ECR  (shopeasy:<build-number>)
                                          |
          Jenkins updates the image tag in GitHub (shopeasy-manifests repo)
                                          |
                                          v
                      ArgoCD (on EKS) detects the Git change and syncs
                                          |
                                          v
                             ShopEasy is live behind a load balancer
```

| Tool | Role |
|---|---|
| Jenkins (CI) | Build, test, package, push the image, update the image tag in Git |
| ArgoCD (CD) | Watch Git and make the cluster match it |

## Repositories

| Repo | Contents | Watched by |
|---|---|---|
| `shopeasy` | Java source, `Dockerfile`, `Jenkinsfile` | Jenkins |
| `shopeasy-manifests` | Kubernetes YAML in `k8s/` | ArgoCD |

```
shopeasy/
  pom.xml
  Dockerfile
  Jenkinsfile
  src/main/java/com/demo/shop/ShopApplication.java
  src/main/java/com/demo/shop/ProductController.java
  src/main/resources/static/index.html
  src/test/java/com/demo/shop/ProductControllerTest.java

shopeasy-manifests/
  k8s/
    deployment.yaml
    service.yaml
```

---

## Prerequisites

- 2 Ubuntu 22.04/24.04 EC2 instances in the same VPC: `jenkins-server` and `jenkins-agent` (t3.medium)
- Security groups: SSH (22) and Jenkins (8080) from your IP; SSH from the Jenkins server to the agent
- IAM role on the **agent** EC2 with `AmazonEC2ContainerRegistryPowerUser`
- AWS CLI, `kubectl` and `eksctl` on your laptop
- A GitHub account and a Personal Access Token (PAT) with access to both repos
- An EKS cluster (create it before the demo, it takes about 15-20 minutes):

```bash
eksctl create cluster --name demo-eks --region ap-south-1 \
  --nodegroup-name workers --node-type t3.medium --nodes 2 --managed

aws eks update-kubeconfig --name demo-eks --region ap-south-1
kubectl get nodes
```

> Use your own region instead of `ap-south-1`.

---

## Step 1: Install Jenkins (on `jenkins-server`)

```bash
# Java
sudo apt update
sudo apt install -y fontconfig openjdk-21-jre
java -version

# Jenkins repository
sudo mkdir -p /etc/apt/keyrings
sudo wget -O /etc/apt/keyrings/jenkins-keyring.asc \
  https://pkg.jenkins.io/debian-stable/jenkins.io-2026.key
echo "deb [signed-by=/etc/apt/keyrings/jenkins-keyring.asc] https://pkg.jenkins.io/debian-stable binary/" \
  | sudo tee /etc/apt/sources.list.d/jenkins.list > /dev/null

# Install and start Jenkins
sudo apt update
sudo apt install -y jenkins
sudo systemctl start jenkins
sudo systemctl enable jenkins
sudo systemctl status jenkins --no-pager

# First-time admin password
sudo cat /var/lib/jenkins/secrets/initialAdminPassword
```

Open `http://<jenkins-server-ip>:8080`, paste the admin password, choose **Install suggested plugins**, and create the admin user.

## Step 2: Connect an agent (on `jenkins-agent`)

**2.1 Run on `jenkins-agent`:**

```bash
sudo apt update
sudo apt install -y openjdk-21-jre git
sudo adduser --disabled-password --gecos "" jenkins-agent
sudo mkdir -p /home/jenkins-agent/agent
sudo chown jenkins-agent:jenkins-agent /home/jenkins-agent/agent
```

**2.2 Run on `jenkins-server`** (the `jenkins` user exists only on this machine). Create an SSH key and copy the public key it prints:

```bash
sudo -u jenkins mkdir -p -m 700 /var/lib/jenkins/.ssh
sudo -u jenkins ssh-keygen -t ed25519 -f /var/lib/jenkins/.ssh/agent_key -N "" -C "jenkins-controller"
sudo cat /var/lib/jenkins/.ssh/agent_key.pub
```

**2.3 Run on `jenkins-agent`.** Paste the public key from step 2.2 in place of `PASTE_PUBLIC_KEY_HERE`:

```bash
sudo -u jenkins-agent mkdir -p -m 700 /home/jenkins-agent/.ssh
echo "PASTE_PUBLIC_KEY_HERE" | sudo -u jenkins-agent tee -a /home/jenkins-agent/.ssh/authorized_keys
sudo chmod 600 /home/jenkins-agent/.ssh/authorized_keys
```

**2.4 In the Jenkins UI** (browser):

1. **Manage Jenkins -> Credentials -> Global -> Add Credentials**: kind *SSH Username with private key*, ID `agent-ssh`, username `jenkins-agent`, paste the private key. To print it, run this on `jenkins-server`: `sudo cat /var/lib/jenkins/.ssh/agent_key`
2. **Manage Jenkins -> Nodes -> New Node**: name `build-agent-1`, *Permanent Agent*, remote root directory `/home/jenkins-agent/agent`, label `build-agent`, launch method *Launch agents via SSH*, host = agent private IP, credentials `agent-ssh`, **Host Key Verification Strategy = Non verifying Verification Strategy** (change it from the default, *Known hosts file*).
3. Save. The node log should end with **Agent successfully connected and online**.
4. Set the built-in node's **Number of executors** to `0` so builds only run on the agent.

## Step 3: A basic pipeline

Create a **Pipeline** job and paste this script:

```groovy
pipeline {
    agent { label 'build-agent' }      // run on the agent

    stages {                           // the steps, in order
        stage('Hello') {
            steps {
                echo 'Hello students!'
                sh 'hostname && whoami'
            }
        }
    }

    post {                             // after the run
        success { echo 'Pipeline passed' }
        failure { echo 'Pipeline failed' }
    }
}
```

| Word | Meaning |
|---|---|
| `pipeline` | The whole recipe |
| `agent` | Which machine runs it |
| `stages / stage` | Big phases: Build, Test, Package... |
| `steps` | Commands inside a stage |
| `environment` | Variables |
| `post` | What to do after the run |

## Step 4: Install tools on the agent

```bash
sudo apt install -y maven docker.io unzip curl
sudo systemctl enable --now docker
sudo usermod -aG docker jenkins-agent

curl "https://awscli.amazonaws.com/awscli-exe-linux-x86_64.zip" -o awscliv2.zip
unzip -q awscliv2.zip && sudo ./aws/install
```

In the Jenkins UI, go to **Nodes -> build-agent-1 -> Disconnect**, then **Launch agent**. Verify:

```bash
sudo -u jenkins-agent docker ps
sudo -u jenkins-agent aws sts get-caller-identity
mvn -version
```

**Plugins** (Manage Jenkins -> Plugins): Pipeline, Git, GitHub Integration, Credentials Binding, JUnit, Pipeline: Stage View.

**GitHub credential** (Manage Jenkins -> Credentials -> Global -> Add): *Username with password*, username = your GitHub username, password = your PAT, ID `github-creds`.

## Step 5: Build, test and package with Maven

**pom.xml**

```xml
<?xml version="1.0" encoding="UTF-8"?>
<project xmlns="http://maven.apache.org/POM/4.0.0"
         xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance"
         xsi:schemaLocation="http://maven.apache.org/POM/4.0.0 http://maven.apache.org/xsd/maven-4.0.0.xsd">
  <modelVersion>4.0.0</modelVersion>
  <parent>
    <groupId>org.springframework.boot</groupId>
    <artifactId>spring-boot-starter-parent</artifactId>
    <version>3.3.5</version>
  </parent>
  <groupId>com.demo</groupId>
  <artifactId>shopeasy</artifactId>
  <version>1.0.0</version>
  <properties>
    <java.version>17</java.version>
  </properties>
  <dependencies>
    <dependency>
      <groupId>org.springframework.boot</groupId>
      <artifactId>spring-boot-starter-web</artifactId>
    </dependency>
    <dependency>
      <groupId>org.springframework.boot</groupId>
      <artifactId>spring-boot-starter-test</artifactId>
      <scope>test</scope>
    </dependency>
  </dependencies>
  <build>
    <finalName>shopeasy</finalName>
    <plugins>
      <plugin>
        <groupId>org.springframework.boot</groupId>
        <artifactId>spring-boot-maven-plugin</artifactId>
      </plugin>
    </plugins>
  </build>
</project>
```

**ShopApplication.java**

```java
package com.demo.shop;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

@SpringBootApplication
public class ShopApplication {
    public static void main(String[] args) {
        SpringApplication.run(ShopApplication.class, args);
    }
}
```

**ProductController.java**

```java
package com.demo.shop;

import java.util.List;
import java.util.Map;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class ProductController {

    @GetMapping("/api/products")
    public List<Map<String, Object>> products() {
        return List.of(
            Map.of("name", "Wireless Headphones", "price", 1999),
            Map.of("name", "Running Shoes", "price", 2999),
            Map.of("name", "Backpack", "price", 1499)
        );
    }
}
```

**ProductControllerTest.java**

```java
package com.demo.shop;

import static org.junit.jupiter.api.Assertions.assertEquals;
import org.junit.jupiter.api.Test;

class ProductControllerTest {
    @Test
    void shouldReturnProducts() {
        assertEquals(3, new ProductController().products().size());
    }
}
```

**src/main/resources/static/index.html** (version 1)

```html
<!DOCTYPE html>
<html>
<head>
  <meta charset="UTF-8">
  <title>ShopEasy</title>
  <style>
    body { font-family: Arial, sans-serif; max-width: 700px; margin: 40px auto; }
    h1 { color: #1a73e8; }
    .card { border: 1px solid #ddd; border-radius: 8px; padding: 12px; margin: 10px 0; }
  </style>
</head>
<body>
  <h1>ShopEasy</h1>
  <p>Version 1.0 - Welcome to our store!</p>
  <div id="list"></div>
  <script>
    fetch('/api/products').then(r => r.json()).then(items => {
      document.getElementById('list').innerHTML = items
        .map(p => `<div class="card"><b>${p.name}</b> - Rs. ${p.price}</div>`).join('');
    });
  </script>
</body>
</html>
```

Run the Maven lifecycle:

```bash
git clone https://github.com/<you>/shopeasy.git && cd shopeasy

mvn clean        # delete old build output
mvn compile      # .java -> .class
mvn test         # run unit tests
mvn package      # build target/shopeasy.jar

java -jar target/shopeasy.jar   # open http://localhost:8080
```

## Step 6: Dockerize and push to AWS ECR

**Dockerfile** (in the `shopeasy` repo root)

```dockerfile
FROM eclipse-temurin:17-jre
WORKDIR /app
COPY target/shopeasy.jar app.jar
EXPOSE 8080
ENTRYPOINT ["java", "-jar", "app.jar"]
```

Create the ECR repository (from your laptop):

```bash
aws ecr create-repository --repository-name shopeasy --region ap-south-1
```

Try it manually on the agent:

```bash
ACCOUNT_ID=$(aws sts get-caller-identity --query Account --output text)
REGION=ap-south-1
ECR=$ACCOUNT_ID.dkr.ecr.$REGION.amazonaws.com

docker build -t shopeasy:test .
docker run -d -p 8081:8080 shopeasy:test

aws ecr get-login-password --region $REGION | docker login --username AWS --password-stdin $ECR
docker tag shopeasy:test $ECR/shopeasy:test
docker push $ECR/shopeasy:test
```

**Manifests repo (`shopeasy-manifests`)**

`k8s/deployment.yaml`

```yaml
apiVersion: apps/v1
kind: Deployment
metadata:
  name: shopeasy
spec:
  replicas: 2
  selector:
    matchLabels:
      app: shopeasy
  template:
    metadata:
      labels:
        app: shopeasy
    spec:
      containers:
        - name: shopeasy
          image: <ACCOUNT_ID>.dkr.ecr.ap-south-1.amazonaws.com/shopeasy:test
          ports:
            - containerPort: 8080
```

`k8s/service.yaml`

```yaml
apiVersion: v1
kind: Service
metadata:
  name: shopeasy
spec:
  type: LoadBalancer
  selector:
    app: shopeasy
  ports:
    - port: 80
      targetPort: 8080
```

**Jenkinsfile** (in the `shopeasy` repo). Replace `<ACCOUNT_ID>` and `<you>`.

```groovy
pipeline {
    agent { label 'build-agent' }

    environment {
        AWS_REGION   = 'ap-south-1'
        ECR_REGISTRY = '<ACCOUNT_ID>.dkr.ecr.ap-south-1.amazonaws.com'
        ECR_URI      = "${ECR_REGISTRY}/shopeasy"
        IMAGE_TAG    = "${BUILD_NUMBER}"
    }

    stages {
        stage('Checkout') {
            steps { checkout scm }
        }

        stage('Build') {
            steps { sh 'mvn -B clean compile' }
        }

        stage('Test') {
            steps { sh 'mvn -B test' }
            post {
                always { junit 'target/surefire-reports/*.xml' }
            }
        }

        stage('Package') {
            steps { sh 'mvn -B package -DskipTests' }
        }

        stage('Docker Build') {
            steps { sh 'docker build -t ${ECR_URI}:${IMAGE_TAG} .' }
        }

        stage('Push to ECR') {
            steps {
                sh '''
                  aws ecr get-login-password --region ${AWS_REGION} | \
                    docker login --username AWS --password-stdin ${ECR_REGISTRY}
                  docker push ${ECR_URI}:${IMAGE_TAG}
                '''
            }
        }

        stage('Update Manifest (GitOps)') {
            steps {
                withCredentials([usernamePassword(credentialsId: 'github-creds',
                        usernameVariable: 'GIT_USER', passwordVariable: 'GIT_TOKEN')]) {
                    sh '''
                      rm -rf manifests
                      git clone https://${GIT_USER}:${GIT_TOKEN}@github.com/<you>/shopeasy-manifests.git manifests
                      cd manifests
                      sed -i "s|image: .*|image: ${ECR_URI}:${IMAGE_TAG}|" k8s/deployment.yaml
                      git config user.email "jenkins@demo.local"
                      git config user.name "jenkins"
                      git commit -am "Deploy shopeasy image ${IMAGE_TAG}"
                      git push origin main
                    '''
                }
            }
        }
    }

    post {
        success { echo "Image ${IMAGE_TAG} built, pushed and manifest updated" }
        failure { echo 'Pipeline failed' }
        always  { sh 'docker image prune -f || true' }
    }
}
```

**Create the Jenkins job**

1. **New Item -> Pipeline**, name `shopeasy-pipeline`.
2. Pipeline -> *Pipeline script from SCM* -> Git -> `shopeasy` repo URL, credentials `github-creds`, branch `*/main`, script path `Jenkinsfile`.
3. Tick **GitHub hook trigger for GITScm polling**.
4. In GitHub (`shopeasy` repo) -> **Settings -> Webhooks -> Add webhook**: payload URL `http://<jenkins-server-ip>:8080/github-webhook/`, content type `application/json`, event *Just the push event*.
5. Click **Build Now** for the first run.

## Step 7: Install ArgoCD on EKS

```bash
kubectl create namespace argocd

kubectl apply -n argocd --server-side --force-conflicts \
  -f https://raw.githubusercontent.com/argoproj/argo-cd/stable/manifests/install.yaml

kubectl get pods -n argocd -w
```

Expose the UI with a load balancer:

```bash
kubectl patch svc argocd-server -n argocd -p '{"spec": {"type": "LoadBalancer"}}'
kubectl get svc argocd-server -n argocd
```

Or use port-forward and open `https://localhost:8443`:

```bash
kubectl port-forward svc/argocd-server -n argocd 8443:443
```

Get the admin password (user is `admin`):

```bash
kubectl -n argocd get secret argocd-initial-admin-secret \
  -o jsonpath="{.data.password}" | base64 -d; echo
```

## Step 8: Use the ArgoCD UI

**Add the repo:** *Settings -> Repositories -> Connect Repo* -> HTTPS -> `https://github.com/<you>/shopeasy-manifests.git` -> GitHub username + PAT -> **Connect**.

**Permissions:**
- Use a read-only GitHub token for ArgoCD (fine-grained PAT, only the manifests repo, `Contents: Read-only`).
- To give everyone else view-only access in ArgoCD:

```bash
kubectl patch configmap argocd-rbac-cm -n argocd --type merge \
  -p '{"data": {"policy.default": "role:readonly"}}'
```

**Create the app:** *+ NEW APP* with these values:

| Field | Value |
|---|---|
| Application Name | `shopeasy` |
| Project | `default` |
| Sync Policy | Automatic (tick *Prune Resources* and *Self Heal*) |
| Sync Options | Auto-Create Namespace |
| Repository URL | `https://github.com/<you>/shopeasy-manifests.git` |
| Revision | `main` |
| Path | `k8s` |
| Cluster URL | `https://kubernetes.default.svc` |
| Namespace | `shopeasy` |

Or declaratively (save as `application.yaml`):

```yaml
apiVersion: argoproj.io/v1alpha1
kind: Application
metadata:
  name: shopeasy
  namespace: argocd
spec:
  project: default
  source:
    repoURL: https://github.com/<you>/shopeasy-manifests.git
    targetRevision: main
    path: k8s
  destination:
    server: https://kubernetes.default.svc
    namespace: shopeasy
  syncPolicy:
    automated:
      prune: true
      selfHeal: true
    syncOptions:
      - CreateNamespace=true
```

```bash
kubectl apply -f application.yaml
kubectl get svc shopeasy -n shopeasy     # open the EXTERNAL-IP hostname in a browser
```

---

## The live demo: ship a new feature with `git push`

1. In `ProductController.java`, add a fourth product (and change the test from `3` to `4`):

   ```java
   Map.of("name", "Smart Watch", "price", 4999)
   ```

2. In `index.html`, update the version text and add a banner:

   ```html
   <p>Version 2.0 - Now with more products!</p>
   <div style="background:#ffeb3b;padding:10px;border-radius:8px;">
     FLASH SALE: 20% off all items today only!
   </div>
   ```

3. Push:

   ```bash
   git add . && git commit -m "feat: flash sale banner and smart watch" && git push origin main
   ```

4. Watch the chain: Jenkins build goes green -> new tag in ECR -> Jenkins commit in `shopeasy-manifests` -> ArgoCD goes OutOfSync, Syncing, Healthy (click **Refresh** to skip the wait) -> rolling update:

   ```bash
   kubectl get pods -n shopeasy -w
   ```

5. Refresh the browser: **Version 2.0** with the banner and the Smart Watch.

### Bonus demos

- **Rollback:** ArgoCD -> `shopeasy` -> *History and Rollback*.
- **Self-heal:** run `kubectl scale deployment shopeasy -n shopeasy --replicas=5` and watch ArgoCD set it back to 2.

---

## Is Jenkins required to deploy with ArgoCD?

**No.** ArgoCD only needs a Git repo with Kubernetes manifests. It does not care who updates the repo. You can edit the YAML by hand, use GitHub Actions or GitLab CI, or use Argo CD Image Updater.

A CI tool is still needed to compile, test and build the container image, because ArgoCD does not build images.

## Clean up

```bash
kubectl delete application shopeasy -n argocd
eksctl delete cluster --name demo-eks --region ap-south-1
aws ecr delete-repository --repository-name shopeasy --force --region ap-south-1
# then terminate the two EC2 instances
```
