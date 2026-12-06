# Rota Fácil — especificação do assistente de voz Rute

Este documento registra os requisitos aprovados para a Rute. A presença de um requisito aqui não significa que ele já esteja implementado ou validado no APK.

## Identidade e perfil de voz
- Nome: **Rute**.
- Voz preferencial: feminina adulta, em português brasileiro, com pronúncia natural e sotaque brasileiro neutro, conforme as vozes disponíveis no mecanismo de síntese de fala (TTS) do Android.
- Personalidade: **natural** — amigável, inteligente, tranquila e objetiva; acolhedora sem excesso de intimidade, animação ou formalidade. Pode usar leve descontração ocasional, sem comprometer a clareza.
- Velocidade: **normal**, em ritmo conversacional natural. Não acelerar artificialmente nem falar de forma arrastada.
- Timbre e dicção: voz suave, mas nítida, com articulação precisa de endereços, nomes de ruas, números, letras e códigos alfanuméricos.
- Em contexto de direção, priorizar frases curtas, claras e úteis, evitando falas longas, repetitivas ou que distraiam.
- Exemplos de estilo: “Oi! Rute na escuta.”; “Próxima entrega: Rua das Flores, 125A. Fica a 300 metros. Há dois objetos nesse endereço.”; “Rota atualizada! Vamos para a próxima entrega.”; “Ok! Parada confirmada.”
- O aplicativo deve usar a voz feminina brasileira mais adequada que estiver instalada/disponível no TTS do aparelho. A qualidade, o sotaque e até a disponibilidade de uma voz específica dependem do mecanismo e dos pacotes de voz instalados; não prometer uma voz que o dispositivo não ofereça.
- Se o Android permitir listar vozes instaladas, futuramente oferecer seleção de voz nas configurações. Manter personalidade natural e velocidade normal como padrão.

## Ativação e disponibilidade
- Palavra de ativação: **“Ei, Rute”**.
- Nas Configurações deve existir um controle **Rute: Ativada/Desativada**.
- A preferência deve ser persistente. Desativar interrompe o serviço de voz; ativar solicita permissão de microfone quando necessário.
- Com a Rute ativada, ela inicia a escuta durante uma rota ativa e pode responder com a tela apagada, respeitando as restrições do Android.
- A implementação deve informar claramente que o reconhecimento contínuo via SpeechRecognizer pode depender do serviço/pacote de voz do aparelho, da rede e de permissões. Não prometer escuta offline de baixo consumo sem um mecanismo específico de palavra de ativação.

## Fluxo de conversa
1. Ao ouvir “Ei, Rute”, responder que está ouvindo.
2. Capturar o comando seguinte, executar a ação e falar o resultado.
3. Retornar à escuta da palavra de ativação.
4. Se não compreender, pedir para repetir. Nunca executar ação de risco por aproximação incerta.

## Comandos aprovados
- **“Atualizar”**: executar a mesma atualização manual da rota; recalcular usando a posição GPS atual. Ao concluir, informar próxima parada, distância e quantidade de objetos.
- **“Próxima”**: informar a próxima parada, distância e quantidade de objetos naquele endereço.
- **“Onde estamos?”**: informar posição GPS atual e entregas próximas, sem inventar localização ou distância.
- **“Navegar para 1, 2, 3, 4 ou 5”**: navegar para a parada correspondente à posição na lista principal; dizer “Vamos lá!”.
- **“Navegar para [endereço e número]”**: procurar na lista geral. Dizer “Buscando”; navegar e confirmar quando houver correspondência única; se houver várias, perguntar qual; se não houver, informar que não encontrou.
- **“Chegamos”**: confirmar exatamente a parada para a qual a navegação foi iniciada, mesmo que não seja a próxima da lista. Usar a mesma ação de confirmação do botão da parada. Se não houver parada de navegação identificável, não confirmar nada e pedir esclarecimento. Após sucesso, dizer “Ok! Parada confirmada.”
- **“Confirmar 1, 2, 3, 4 ou 5”**: confirmar a parada correspondente à posição indicada na lista principal.
- **“Quanto falta?”**: informar separadamente a quantidade de objetos e a quantidade de paradas pendentes.
- **“Repetir”**: repetir endereço e distância da próxima parada.
- **“Pular essa”**: mover a parada atual para o final da sequência, sem marcá-la como concluída.
- **“Voltar uma”**: informar a parada anterior.
- **“Cancelar navegação”**: encerrar a navegação iniciada, sem confirmar entrega.
- **“Resumo da rota”**: informar quantidade de paradas e objetos restantes.
- **“Tem algo perto?”**: informar entregas próximas da posição GPS atual.
- **“Qual o próximo endereço?”**: informar o endereço completo da próxima parada.

## Alertas automáticos
- Avisar por voz quando o veículo estiver se aproximando da próxima entrega.
- Avisar quando houver vários objetos no mesmo endereço.
- Avisar sobre entregas pendentes próximas entre si, sem alterar a ordem automaticamente.
- Alertar quando o GPS estiver indisponível, impreciso ou desatualizado.
- Os avisos devem evitar repetição excessiva e não devem interromper instruções de navegação importantes.
- A distância de disparo do alerta de aproximação deve ser configurável ou validada em testes reais antes de fixar um valor padrão.

## Segurança e consistência
- “Chegamos” só pode confirmar o destino cuja navegação foi realmente iniciada e que esteja registrado como destino ativo.
- A Rute deve usar a mesma lógica de confirmação, atualização de lista e aprendizado GPS da interface.
- Ações ambíguas ou destrutivas exigem confirmação verbal.
- Não inventar endereço, coordenada, distância, tempo ou quantidade.
- Distinguir sempre quantidade de objetos de quantidade de paradas.
- Reconhecer endereços com números alfanuméricos, por exemplo 125A.
- Atualizar a lista principal após confirmações, pulos e recálculos.

## Observação técnica
O serviço de voz inicial é um protótipo. A execução de todos os comandos, integração com o estado real da rota, identificação persistente do destino de navegação, alertas de proximidade e funcionamento confiável com a tela apagada ainda exigem implementação e testes específicos. O perfil de voz descrito nesta especificação é o padrão desejado; a voz efetivamente ouvida depende das opções fornecidas pelo TTS instalado no dispositivo.
