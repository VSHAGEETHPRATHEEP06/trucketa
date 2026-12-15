output "map_url" {
  value = "http://${aws_lb.main.dns_name}/"
}

output "grafana_url" {
  value = "http://${aws_lb.main.dns_name}:${local.listener_ports.grafana}/"
}

output "ingest_url" {
  value = "http://${aws_lb.main.dns_name}:${local.listener_ports.ingest}"
}

output "ops_instance_id" {
  description = "For Session Manager: the EC2 console's Connect button, or aws ssm start-session --target <id>."
  value       = aws_instance.ops.id
}

output "results_bucket" {
  value = aws_s3_bucket.results.bucket
}

output "kafka_bootstrap_brokers" {
  value = aws_msk_cluster.main.bootstrap_brokers_tls
}
