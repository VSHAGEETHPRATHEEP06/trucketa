# One load balancer, open only to var.allowed_cidrs (network.tf): the map on port 80, Grafana on 3000 and the ingest
# API on 8085. Plain HTTP: a demo has no domain to hold a certificate for.

resource "aws_lb" "main" {
  name               = "trucketa"
  load_balancer_type = "application"
  security_groups    = [aws_security_group.alb.id]
  subnets            = aws_subnet.public[*].id
  # The map's update streams (Server-Sent Events) can stay quiet for minutes while a route stands still.
  idle_timeout = 600
}

resource "aws_lb_target_group" "tracking_api" {
  name                 = "trucketa-tracking-api"
  port                 = 8087
  protocol             = "HTTP"
  target_type          = "ip"
  vpc_id               = aws_vpc.main.id
  deregistration_delay = 10

  health_check {
    path                = "/actuator/health"
    matcher             = "200"
    interval            = 10
    healthy_threshold   = 2
    unhealthy_threshold = 3
  }
}

resource "aws_lb_target_group" "ingest_api" {
  name                 = "trucketa-ingest-api"
  port                 = 8085
  protocol             = "HTTP"
  target_type          = "ip"
  vpc_id               = aws_vpc.main.id
  deregistration_delay = 10

  health_check {
    path                = "/actuator/health"
    matcher             = "200"
    interval            = 10
    healthy_threshold   = 2
    unhealthy_threshold = 3
  }
}

resource "aws_lb_target_group" "grafana" {
  name        = "trucketa-grafana"
  port        = 3000
  protocol    = "HTTP"
  target_type = "instance"
  vpc_id      = aws_vpc.main.id

  health_check {
    path    = "/api/health"
    matcher = "200"
  }
}

resource "aws_lb_target_group_attachment" "grafana" {
  target_group_arn = aws_lb_target_group.grafana.arn
  target_id        = aws_instance.ops.id
  port             = 3000
}

locals {
  listener_targets = {
    map     = aws_lb_target_group.tracking_api.arn
    grafana = aws_lb_target_group.grafana.arn
    ingest  = aws_lb_target_group.ingest_api.arn
  }
}

resource "aws_lb_listener" "main" {
  for_each = local.listener_ports

  load_balancer_arn = aws_lb.main.arn
  port              = each.value
  protocol          = "HTTP"

  default_action {
    type             = "forward"
    target_group_arn = local.listener_targets[each.key]
  }
}
