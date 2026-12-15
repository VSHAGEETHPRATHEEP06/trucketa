# The services on ECS Fargate, on arm64 (Graviton), from the images in ECR (ADR 0022).

data "aws_ecr_repository" "service" {
  for_each = toset(["ingest-api", "tracking-streams", "notifier", "tracking-api", "history", "travel-times", "fleet-simulator"])

  name = "trucketa/${each.key}"
}

resource "aws_ecs_cluster" "main" {
  name = "trucketa"
}

# Each task registers its address as <service>.trucketa.internal. That is how the services find Schema Registry,
# the simulator finds the ingest API, and Prometheus finds every task.
resource "aws_service_discovery_private_dns_namespace" "main" {
  name = "trucketa.internal"
  vpc  = aws_vpc.main.id
}

resource "aws_service_discovery_service" "task" {
  for_each = toset(concat(keys(local.service_ports), ["schema-registry"]))

  name          = each.key
  force_destroy = true

  dns_config {
    namespace_id   = aws_service_discovery_private_dns_namespace.main.id
    routing_policy = "MULTIVALUE"

    dns_records {
      type = "A"
      ttl  = 10
    }
  }
}

resource "aws_cloudwatch_log_group" "task" {
  for_each = toset(local.log_groups)

  name              = "/trucketa/${each.key}"
  retention_in_days = 7
}

locals {
  namespace = aws_service_discovery_private_dns_namespace.main.name

  # The services, by the port each listens on. Counts and sizes are in var.tasks.
  service_ports = {
    "ingest-api"       = 8085
    "tracking-streams" = 8086
    "tracking-api"     = 8087
    "history"          = 8088
    "notifier"         = 8089
  }

  # Given to every TruckETA container: Kafka over TLS, Schema Registry through Cloud Map, and traces to Tempo on
  # the ops instance (ADR 0019).
  common_env = {
    KAFKA_BOOTSTRAP_SERVERS        = aws_msk_cluster.main.bootstrap_brokers_tls
    SPRING_KAFKA_SECURITY_PROTOCOL = "SSL"
    SCHEMA_REGISTRY_URL            = "http://schema-registry.${local.namespace}:8081"
    OTEL_EXPORTER_OTLP_ENDPOINT    = "http://${aws_instance.ops.private_ip}:4318"
    OTEL_RESOURCE_ATTRIBUTES       = "deployment.environment.name=aws"
  }

  postgres_env = {
    POSTGRES_HOST = aws_db_instance.postgres.address
    POSTGRES_PORT = tostring(aws_db_instance.postgres.port)
    POSTGRES_DB   = aws_db_instance.postgres.db_name
    POSTGRES_USER = aws_db_instance.postgres.username
  }

  # Read by ECS from the secret RDS keeps, and given to the container as POSTGRES_PASSWORD.
  postgres_password = [{
    name      = "POSTGRES_PASSWORD"
    valueFrom = "${aws_db_instance.postgres.master_user_secret[0].secret_arn}:password::"
  }]

  # Each service's own settings, on top of common_env.
  service_env = {
    "ingest-api" = {}
    # One warm copy of each state store on the other task, so a crashed task's work restores from it.
    "tracking-streams" = { STANDBY_REPLICAS = "1" }
    "notifier"         = { STANDBY_REPLICAS = "1" }
    "tracking-api" = {
      REDIS_HOST                    = aws_elasticache_replication_group.redis.primary_endpoint_address
      REDIS_PORT                    = "6379"
      SPRING_DATA_REDIS_SSL_ENABLED = "true"
    }
    "history" = local.postgres_env
  }

  # The services behind the load balancer.
  service_target_groups = {
    "ingest-api"   = aws_lb_target_group.ingest_api.arn
    "tracking-api" = aws_lb_target_group.tracking_api.arn
  }

  # As in docker-compose.yml: the image has no curl, so the request goes over bash's /dev/tcp, and only HTTP 200
  # counts (503 means DOWN). ECS replaces a task whose Streams client has shut down (ADR 0012).
  health_check = { for name, port in local.service_ports : name => {
    command     = ["CMD", "bash", "-c", "exec 3<>/dev/tcp/127.0.0.1/${port} && printf 'GET /actuator/health HTTP/1.0\\r\\n\\r\\n' >&3 && head -1 <&3 | grep -q ' 200'"]
    interval    = 10
    timeout     = 5
    retries     = 3
    startPeriod = 120
  } }

  # The nightly job, and the simulator for demos of the map.
  jobs = {
    "travel-times"    = { cpu = 1024, memory = 2048 }
    "fleet-simulator" = { cpu = 512, memory = 1024 }
  }

  job_env = {
    "travel-times" = local.postgres_env
    "fleet-simulator" = {
      INGEST_URL                = "http://ingest-api.${local.namespace}:8085"
      TRUCKETA_SIMULATOR_TRUCKS = tostring(max(var.simulator_trucks, 1))
    }
  }

  log_groups = concat(keys(local.service_ports), keys(local.jobs), ["schema-registry", "kafka-init"])

  log_configuration = { for name in local.log_groups : name => {
    logDriver = "awslogs"
    options = {
      awslogs-group         = aws_cloudwatch_log_group.task[name].name
      awslogs-region        = var.region
      awslogs-stream-prefix = name
    }
  } }

  task_network = {
    subnets          = aws_subnet.public[*].id
    security_groups  = [aws_security_group.services.id]
    assign_public_ip = true
  }
}

resource "aws_ecs_task_definition" "schema_registry" {
  family                   = "trucketa-schema-registry"
  requires_compatibilities = ["FARGATE"]
  network_mode             = "awsvpc"
  cpu                      = 512
  memory                   = 1024
  execution_role_arn       = aws_iam_role.execution.arn

  runtime_platform {
    operating_system_family = "LINUX"
    cpu_architecture        = "ARM64"
  }

  container_definitions = jsonencode([{
    name         = "schema-registry"
    image        = "confluentinc/cp-schema-registry:8.4.1"
    essential    = true
    portMappings = [{ containerPort = 8081, protocol = "tcp" }]
    environment = [
      { name = "SCHEMA_REGISTRY_HOST_NAME", value = "schema-registry.${local.namespace}" },
      { name = "SCHEMA_REGISTRY_LISTENERS", value = "http://0.0.0.0:8081" },
      {
        name  = "SCHEMA_REGISTRY_KAFKASTORE_BOOTSTRAP_SERVERS"
        value = join(",", [for broker in split(",", aws_msk_cluster.main.bootstrap_brokers_tls) : "SSL://${broker}"])
      },
      { name = "SCHEMA_REGISTRY_KAFKASTORE_SECURITY_PROTOCOL", value = "SSL" },
      { name = "SCHEMA_REGISTRY_SCHEMA_COMPATIBILITY_LEVEL", value = "backward" },
    ]
    # The image has no curl; the port opens only once the registry is ready.
    healthCheck = {
      command     = ["CMD-SHELL", "bash -c '</dev/tcp/127.0.0.1/8081'"]
      interval    = 10
      timeout     = 5
      retries     = 3
      startPeriod = 120
    }
    logConfiguration = local.log_configuration["schema-registry"]
  }])
}

resource "aws_ecs_service" "schema_registry" {
  name                  = "schema-registry"
  cluster               = aws_ecs_cluster.main.id
  task_definition       = aws_ecs_task_definition.schema_registry.arn
  desired_count         = 1
  launch_type           = "FARGATE"
  wait_for_steady_state = true

  network_configuration {
    subnets          = local.task_network.subnets
    security_groups  = local.task_network.security_groups
    assign_public_ip = local.task_network.assign_public_ip
  }

  service_registries {
    registry_arn = aws_service_discovery_service.task["schema-registry"].arn
  }

  deployment_circuit_breaker {
    enable   = true
    rollback = false
  }
}

resource "aws_ecs_task_definition" "service" {
  for_each = local.service_ports

  family                   = "trucketa-${each.key}"
  requires_compatibilities = ["FARGATE"]
  network_mode             = "awsvpc"
  cpu                      = var.tasks[each.key].cpu
  memory                   = var.tasks[each.key].memory
  execution_role_arn       = aws_iam_role.execution.arn
  task_role_arn            = aws_iam_role.task.arn

  runtime_platform {
    operating_system_family = "LINUX"
    cpu_architecture        = "ARM64"
  }

  container_definitions = jsonencode([{
    name         = each.key
    image        = "${data.aws_ecr_repository.service[each.key].repository_url}:${var.image_tag}"
    essential    = true
    portMappings = [{ containerPort = each.value, protocol = "tcp" }]
    environment = [
      for name, value in merge(local.common_env, local.service_env[each.key], {
        PORT              = tostring(each.value)
        OTEL_SERVICE_NAME = each.key
      }) : { name = name, value = value }
    ]
    secrets     = each.key == "history" ? local.postgres_password : []
    healthCheck = local.health_check[each.key]
    # ECS's init process starts the JVM, so the JVM is not process 1 and a kill -9 in the kill test reaches it, as
    # a crash would. ECS Exec needs it too.
    linuxParameters  = { initProcessEnabled = true }
    logConfiguration = local.log_configuration[each.key]
  }])
}

resource "aws_ecs_service" "service" {
  for_each = local.service_ports

  name                   = each.key
  cluster                = aws_ecs_cluster.main.id
  task_definition        = aws_ecs_task_definition.service[each.key].arn
  desired_count          = var.tasks[each.key].count
  launch_type            = "FARGATE"
  enable_execute_command = true
  # The apply returns once every service runs the tasks asked for, all of them healthy.
  wait_for_steady_state             = true
  health_check_grace_period_seconds = contains(keys(local.service_target_groups), each.key) ? 180 : null

  network_configuration {
    subnets          = local.task_network.subnets
    security_groups  = local.task_network.security_groups
    assign_public_ip = local.task_network.assign_public_ip
  }

  service_registries {
    registry_arn = aws_service_discovery_service.task[each.key].arn
  }

  dynamic "load_balancer" {
    for_each = { for name, arn in local.service_target_groups : name => arn if name == each.key }

    content {
      target_group_arn = load_balancer.value
      container_name   = each.key
      container_port   = each.value
    }
  }

  # A deployment whose tasks keep failing stops instead of retrying for ever, and the apply fails.
  deployment_circuit_breaker {
    enable   = true
    rollback = false
  }

  depends_on = [terraform_data.topics, aws_ecs_service.schema_registry, aws_lb_listener.main]
}

resource "aws_ecs_task_definition" "job" {
  for_each = local.jobs

  family                   = "trucketa-${each.key}"
  requires_compatibilities = ["FARGATE"]
  network_mode             = "awsvpc"
  cpu                      = each.value.cpu
  memory                   = each.value.memory
  execution_role_arn       = aws_iam_role.execution.arn

  runtime_platform {
    operating_system_family = "LINUX"
    cpu_architecture        = "ARM64"
  }

  container_definitions = jsonencode([{
    name      = each.key
    image     = "${data.aws_ecr_repository.service[each.key].repository_url}:${var.image_tag}"
    essential = true
    environment = [
      for name, value in merge(local.common_env, local.job_env[each.key], { OTEL_SERVICE_NAME = each.key }) :
      { name = name, value = value }
    ]
    secrets          = each.key == "travel-times" ? local.postgres_password : []
    logConfiguration = local.log_configuration[each.key]
  }])
}

# For a demo of the map: var.simulator_trucks trucks driving around the depot, sending their fixes to the ingest API.
resource "aws_ecs_service" "fleet_simulator" {
  name            = "fleet-simulator"
  cluster         = aws_ecs_cluster.main.id
  task_definition = aws_ecs_task_definition.job["fleet-simulator"].arn
  desired_count   = var.simulator_trucks > 0 ? 1 : 0
  launch_type     = "FARGATE"

  network_configuration {
    subnets          = local.task_network.subnets
    security_groups  = local.task_network.security_groups
    assign_public_ip = local.task_network.assign_public_ip
  }

  depends_on = [aws_ecs_service.service]
}

# The nightly travel-time job (ADR 0015), at 04:00 in Colombo: a day is rolled up for good 3 hours after it ends.
resource "aws_scheduler_schedule" "travel_times" {
  name                         = "trucketa-travel-times"
  schedule_expression          = "cron(0 4 * * ? *)"
  schedule_expression_timezone = "Asia/Colombo"

  flexible_time_window {
    mode = "OFF"
  }

  target {
    arn      = aws_ecs_cluster.main.arn
    role_arn = aws_iam_role.scheduler.arn

    ecs_parameters {
      task_definition_arn = aws_ecs_task_definition.job["travel-times"].arn
      launch_type         = "FARGATE"

      network_configuration {
        subnets          = local.task_network.subnets
        security_groups  = local.task_network.security_groups
        assign_public_ip = local.task_network.assign_public_ip
      }
    }
  }
}
