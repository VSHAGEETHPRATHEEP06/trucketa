# Kafka on Amazon MSK with Standard brokers (ADR 0022): two brokers in two availability zones, TLS between clients
# and brokers, and no client authentication. Only the services' and the ops instance's security groups reach them.
# Kafka Streams creates its own internal topics, and exactly-once works, as on the local broker.

resource "aws_msk_configuration" "main" {
  name = "trucketa"

  # As locally: a topic exists only if create-topics.sh created it (ADR 0008).
  server_properties = <<-EOT
    auto.create.topics.enable=false
  EOT
}

resource "aws_msk_cluster" "main" {
  cluster_name           = "trucketa"
  kafka_version          = var.kafka_version
  number_of_broker_nodes = 2

  broker_node_group_info {
    instance_type   = var.kafka_broker_type
    client_subnets  = aws_subnet.private[*].id
    security_groups = [aws_security_group.kafka.id]

    storage_info {
      ebs_storage_info {
        volume_size = 100
      }
    }
  }

  configuration_info {
    arn      = aws_msk_configuration.main.arn
    revision = aws_msk_configuration.main.latest_revision
  }

  client_authentication {
    unauthenticated = true
  }

  encryption_info {
    encryption_in_transit {
      client_broker = "TLS"
      in_cluster    = true
    }
  }
}

# The topics, from the script kafka-init runs locally, with two replicas instead of one (ADR 0008).
resource "aws_ecs_task_definition" "kafka_init" {
  family                   = "trucketa-kafka-init"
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
    name       = "kafka-init"
    image      = "apache/kafka:4.4.0"
    essential  = true
    entryPoint = ["/bin/bash", "-c"]
    command    = [file("${path.module}/../../create-topics.sh")]
    environment = [
      { name = "KAFKA_BOOTSTRAP_SERVERS", value = aws_msk_cluster.main.bootstrap_brokers_tls },
      { name = "KAFKA_SECURITY_PROTOCOL", value = "SSL" },
      { name = "REPLICATION_FACTOR", value = "2" },
    ]
    logConfiguration = local.log_configuration["kafka-init"]
  }])
}

# Runs the topics task once, and again whenever its definition changes. The services start after it has succeeded.
resource "terraform_data" "topics" {
  triggers_replace = [aws_ecs_task_definition.kafka_init.arn]

  provisioner "local-exec" {
    command = "bash ${path.module}/run-task.sh"

    environment = {
      AWS_REGION      = var.region
      CLUSTER         = aws_ecs_cluster.main.name
      TASK_DEFINITION = aws_ecs_task_definition.kafka_init.arn
      SUBNETS         = join(",", aws_subnet.public[*].id)
      SECURITY_GROUP  = aws_security_group.services.id
    }
  }
}
