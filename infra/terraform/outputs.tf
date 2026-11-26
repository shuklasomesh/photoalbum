output "media_bucket" {
  value = aws_s3_bucket.media.bucket
}

output "jobs_queue_url" {
  value = aws_sqs_queue.jobs.id
}
