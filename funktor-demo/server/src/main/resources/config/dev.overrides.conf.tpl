# Copy to dev.overrides.conf (gitignored). Safe by default: a dev box sends no mail.
devOverrides {
  mailing {
    disableEmails = true
    # To receive the mail instead, set disableEmails = false and send everything to your own inbox:
    # destination = "you@example.com"
    ignoreDomains = ["example.com"]
  }
}
