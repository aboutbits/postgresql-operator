{{- define "postgresql-operator.validateValues" -}}
{{- if and (hasKey .Values "app") (not (kindIs "invalid" .Values.app)) -}}
{{- fail "Helm values under 'app' moved to 'operator' in 1.0.0. Rename 'app:' to 'operator:' in your values. See UPGRADING.md." -}}
{{- end -}}
{{- end -}}
