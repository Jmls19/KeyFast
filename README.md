# Rota Fácil
Aplicativo Android independente para importar listas diárias de entregas e organizar roteiros permanentes.

## Estado inicial
- Projeto Android nativo em Kotlin.
- Seleção de PDF pelo seletor de arquivos do Android.
- Extração de texto com PDFBox Android.
- Identificação inicial de códigos no padrão AA123456789BB.
- Cadastro local de trechos por roteiro, CEP, logradouro, faixa numérica, sentido crescente/decrescente e paridade.
- Persistência local dos dados.

## Próximas etapas
1. Validar o parser com PDFs reais de operação.
2. Melhorar a associação de códigos, endereços, números e CEPs.
3. Implementar ordenação diária por roteiro, incluindo exceções de números aleatórios.
4. Adicionar OCR para PDFs digitalizados.
5. Adicionar importação/exportação e execução das entregas.

## Compilar
Execute `gradle assembleDebug`. O APK será gerado em `app/build/outputs/apk/debug/app-debug.apk`.


Visual refinement: action buttons now use semantic soft colors, rounded touch surfaces and clearer card elevation. GPS and route behavior are unchanged.
