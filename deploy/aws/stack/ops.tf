# The ops instance (ADR 0022): Prometheus, Tempo and Grafana as locally, the Gatling load test from inside the
# region, and the kill test. Reached through Session Manager; no port is open for SSH.

data "aws_ssm_parameter" "al2023_arm64" {
  name = "/aws/service/ami-amazon-linux-latest/al2023-ami-kernel-default-arm64"
}

# The load and kill tests' results. Destroyed with the stack: copy them out first (deploy/aws/README.md).
resource "aws_s3_bucket" "results" {
  bucket_prefix = "trucketa-results-"
  force_destroy = true
}

resource "aws_iam_role" "ops" {
  name_prefix = "trucketa-ops-"
  assume_role_policy = jsonencode({
    Version = "2012-10-17"
    Statement = [{
      Effect    = "Allow"
      Principal = { Service = "ec2.amazonaws.com" }
      Action    = "sts:AssumeRole"
    }]
  })
}

resource "aws_iam_role_policy_attachment" "ops_session_manager" {
  role       = aws_iam_role.ops.name
  policy_arn = "arn:aws:iam::aws:policy/AmazonSSMManagedInstanceCore"
}

resource "aws_iam_role_policy" "ops" {
  name = "results-and-kill-test"
  role = aws_iam_role.ops.id
  policy = jsonencode({
    Version = "2012-10-17"
    Statement = [
      {
        Effect   = "Allow"
        Action   = ["s3:PutObject", "s3:GetObject", "s3:ListBucket"]
        Resource = [aws_s3_bucket.results.arn, "${aws_s3_bucket.results.arn}/*"]
      },
      {
        Effect   = "Allow"
        Action   = ["ecs:ListTasks", "ecs:DescribeTasks", "ecs:DescribeServices", "ecs:ExecuteCommand"]
        Resource = "*"
      },
    ]
  })
}

resource "aws_iam_instance_profile" "ops" {
  name_prefix = "trucketa-ops-"
  role        = aws_iam_role.ops.name
}

resource "aws_instance" "ops" {
  ami                    = data.aws_ssm_parameter.al2023_arm64.insecure_value
  instance_type          = var.ops_instance_type
  subnet_id              = aws_subnet.public[0].id
  vpc_security_group_ids = [aws_security_group.ops.id]
  iam_instance_profile   = aws_iam_instance_profile.ops.name

  user_data_replace_on_change = true
  user_data = templatefile("${path.module}/ops-user-data.sh.tftpl", {
    repo_url = var.repo_url
    repo_ref = var.repo_ref
    # Written to /etc/trucketa.env for the scripts in deploy/aws/ops.
    env = {
      AWS_REGION     = var.region
      CLUSTER        = aws_ecs_cluster.main.name
      INGEST_URL     = "http://${aws_lb.main.dns_name}:${local.listener_ports.ingest}"
      RESULTS_BUCKET = aws_s3_bucket.results.bucket
    }
  })

  root_block_device {
    volume_size = 30
    volume_type = "gp3"
    encrypted   = true
  }

  metadata_options {
    http_tokens = "required"
  }

  tags = { Name = "trucketa-ops" }
}
