# Rota Fácil — requisitos de roteirização adaptativa

Este documento registra os requisitos aprovados para orientar as próximas implementações. Ele não significa que essas funções já estejam presentes no APK atual.

## Importação e associação
- Ao importar cada PDF/lista diária, selecionar um roteiro existente ou criar um novo.
- Cada lista fica vinculada ao roteiro escolhido e alimenta o aprendizado correspondente.

## Referências de cada rota
- Cada rota diária possui uma referência inicial e uma referência final.
- Otimizar o percurso completo, aproveitando corredores habituais e reduzindo deslocamento total, retornos e passagens repetidas.
- Ao recalcular durante a execução, usar o GPS atual como nova origem operacional, preservar a referência final e manter todas as entregas pendentes.

## Recalcular e primeiro carregamento
- No primeiro carregamento de cada nova lista diária, calcular automaticamente a sequência usando a referência inicial e a referência final cadastradas, além das janelas de horário dos pontos diários.
- Associar entregas próximas às paradas diárias correspondentes para organizar os corredores locais e chegar à âncora dentro da janela sempre que a malha viária permitir.
- A ação “Atualizar lista” recalcula a partir da posição GPS atual; “Posição GPS” apenas centraliza o mapa.
- “+ Carga” acrescenta objetos sem reiniciar o ciclo nem reordenar a sequência atual.
- Considerar proximidade, tempo de viagem, trânsito, hábitos aprendidos e particularidades cadastradas.
- Aplicar penalização máxima 5/5 a segmentos viários repetidos, mantendo o cumprimento das janelas dos pontos diários como prioridade superior.
- Exibir previsão individual de chegada nos cartões das paradas, incluindo entregas e pontos diários; calcular com tempos de percurso, espera das janelas e duração de atendimento. Sem dados confiáveis, mostrar previsão indisponível em vez de inventar horário.
- Exibir os três próximos destinos recomendados.

## Aprendizado individual e compartilhamento
- Aprender trajetos habituais, horários, corredores e sequência de regiões com dados GPS.
- Distinguir desvios excepcionais de padrões recorrentes.
- Permitir que um usuário compartilhe um roteiro como referência inicial para outro usuário.
- O novo usuário começa com a referência compartilhada e gradualmente adapta o planejamento aos próprios hábitos.
- Separar dados compartilháveis do roteiro do histórico pessoal de GPS; não compartilhar automaticamente dados pessoais.

## Particularidades por logradouro
- Quando uma entrega for confirmada fora da sequência prevista, perguntar se é número irregular, ponto especial, ambos ou outra particularidade.
- A classificação escolhida para este requisito é **ambos** (número irregular e ponto especial), sem observação adicional.
- Vincular a particularidade ao logradouro e ao roteiro, armazenando a posição GPS da confirmação quando disponível.
- Reutilizar a informação em listas futuras e permitir incluí-la no pacote de roteiro compartilhado.

## GPS, mapas e trânsito
- Usar localização atual do aparelho e serviço de rotas com estimativas de trânsito para comparar destinos por tempo de viagem, não apenas distância em linha reta.
- Separar coordenadas GPS observadas pelo aparelho das coordenadas temporárias fornecidas por serviços de mapas, respeitando os termos de armazenamento aplicáveis.
- A chave de API deve ser configurada por secret seguro, nunca gravada no repositório.

## Estado
- A base inicial 0.1.0 já possui importação básica de PDF, extração heurística de códigos e cadastro simples de trechos.
- Os itens deste documento ainda exigem implementação e validação. O build de depuração atual não deve ser apresentado como se já contivesse GPS, trânsito, aprendizado adaptativo ou otimização completa.
