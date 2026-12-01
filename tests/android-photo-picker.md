# Testar Photo Picker Android

## Verificação de 2026-12-01

- `adb devices`: nenhum dispositivo/emulador ligado. Teste interativo pendente.
- Revisto `NewPhotoScreen.kt`: seleção múltipla de imagens, validação de formato/tamanho, miniaturas e cancelamento sem substituir a seleção anterior.
- Problema observado por inspeção: `sampleSize(4000, 3000, 1600)` devolve 2, produzindo um lado de 2000 px, apesar do comentário prometer no máximo 1600. Os testes existentes esperam esse resultado; não verificam o limite anunciado.
- Risco observado por inspeção: exceções em `query`/`getType` não são tratadas por `inspect`; uma falha de acesso pode interromper a seleção sem repor `busy`.

## Execução manual pendente

Executar num Android 13+ com Photo Picker e num Android antigo com o mecanismo disponível no dispositivo. Registar versão/API, dispositivo e resultado de cada caso.

| Caso | Resultado esperado |
| --- | --- |
| Abrir «Escolher fotografias» | Seletor abre, apresenta imagens e não pede acesso geral à galeria |
| Cancelar sem seleção | Estado vazio, sem fichas criadas |
| Escolher JPEG, PNG, WebP e HEIC válidos | Miniaturas visíveis, contagem correta |
| Cancelar após seleção anterior | Seleção anterior preservada |
| Escolher outras | Nova seleção substitui a anterior |
| Selecionar 20 imagens | Interface responsiva e 20 fichas possíveis |
| Tentar selecionar mais de 20 | Limite respeitado, incluindo no seletor alternativo |
| Imagem de exatamente 20 MiB e acima do limite | Primeira aceite, segunda recusada |
| Imagem corrompida ou formato não aceite | Erro visível, sem criar ficha para o ficheiro |
| Fotografia com orientação EXIF e imagem grande | Orientação correta, sem bloqueio ou falta de memória |
| Criar fichas com seleção mista | Apenas imagens válidas criam fichas, sem duplicação por toque repetido |
| Rodar dispositivo, mudar separador e regressar | Verificar e registar preservação/perda da seleção e ausência de falhas |
| Reabrir app após criar fichas | Verificar acesso às miniaturas e validade das permissões URI |

Não considerar a tarefa concluída apenas com testes unitários: estes não abrem o seletor do sistema.
