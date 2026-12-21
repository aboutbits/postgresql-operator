{{- define "postgresql-operator.validateValues" -}}
{{- if and (hasKey .Values "app") (not (kindIs "invalid" .Values.app)) -}}
{{- fail "Helm values under 'app' moved to 'operator' in 1.0.0. Rename 'app:' to 'operator:' in your values. See UPGRADING.md." -}}
{{- end -}}
{{- /* The chart always adds the `tmp` tmpfs on `/tmp` (see `quarkus.kubernetes.mounts.tmp.path`), so a user volume
named `tmp` or a user mount on `/tmp` would make the API server refuse the Deployment. */ -}}
{{- $operator := .Values.operator | default dict -}}
{{- range ($operator.volumes | default list) -}}
{{- if eq (toString .name) "tmp" -}}
{{- fail "operator.volumes has a volume named 'tmp', but the chart adds its own 'tmp' volume on /tmp. Rename your volume. See UPGRADING.md." -}}
{{- end -}}
{{- end -}}
{{- range ($operator.volumeMounts | default list) -}}
{{- if eq (clean (toString .mountPath)) "/tmp" -}}
{{- fail "operator.volumeMounts has a mount on /tmp, but the chart adds its own 'tmp' tmpfs on /tmp. Remove your mount. See UPGRADING.md." -}}
{{- end -}}
{{- end -}}
{{- end -}}
