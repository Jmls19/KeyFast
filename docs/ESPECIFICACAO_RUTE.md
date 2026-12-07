# Rota Fácil — especificação funcional do assistente de voz Rute

Este documento consolida as decisões aprovadas para a Rute. **Requisito especificado não significa funcionalidade implementada**: o estado real da implementação e os testes pendentes estão registrados na seção final.

## 1. Identidade e perfil de voz

- Nome: **Rute**.
- Voz preferencial: feminina adulta, em português brasileiro, com pronúncia natural e sotaque brasileiro neutro, conforme as vozes disponíveis no mecanismo TTS do Android.
- Personalidade: **natural** — amigável, inteligente, tranquila e objetiva; acolhedora sem excesso de intimidade, animação ou formalidade.
- Velocidade: **normal**, em ritmo conversacional natural. Usar taxa padrão TTS de 1.0 e tom 1.0, sem aceleração artificial ou fala arrastada.
- Dicção clara para nomes de ruas, endereços, números, letras e números alfanuméricos, como 125A.
- Em contexto de direção, usar frases curtas e úteis, evitando falas longas, repetitivas ou que distraiam.
- A voz feminina e o sotaque efetivos dependem do mecanismo e dos pacotes de voz instalados no aparelho. Não prometer uma voz indisponível.
- Se o Android permitir listar vozes instaladas, poderá ser oferecida seleção nas configurações futuramente.

## 2. Ativação e disponibilidade

- Palavra de ativação: **“Ei, Rute”**.
- Nas Configurações deve existir controle persistente **Rute: Ativada/Desativada**.
- Desativar interrompe o serviço de voz; ativar solicita a permissão de microfone quando necessária.
- Com a Rute ativada, ela inicia a escuta durante uma rota ativa e deve continuar disponível com a tela apagada, dentro das restrições do Android e do serviço em primeiro plano.
- O reconhecimento contínuo por Android SpeechRecognizer pode depender do serviço/pacote de voz, da rede, permissões, fabricante e versão do Android. Não prometer escuta offline de baixo consumo sem mecanismo específico de wake-word.
- Ao ouvir “Ei, Rute”, responder: **“Oi! Estou ouvindo. Pode falar.”**
- Se não compreender: **“Não entendi. Pode repetir, por favor?”**
- Se não houver rota ativa: **“Não há uma rota ativa no momento.”**

## 3. Comandos e respostas aprovadas

### 3.1. “Atualizar”
Executar a mesma ação da atualização manual do aplicativo, recalculando a rota a partir da posição GPS atual. Ao concluir, informar a próxima parada, distância e quantidade de objetos.

Resposta de sucesso:
> “Atualizando sua rota... Rota atualizada! A próxima parada é [endereço completo]. Fica a [distância]. Há [quantidade] objetos nessa parada.”

Se o GPS estiver desligado ou indisponível:
> “Não consegui atualizar sua rota porque estou sem sinal de GPS. Verifique se a localização do celular está ativada e tente novamente.”

Se a precisão for insuficiente:
> “O sinal do GPS está fraco e não consigo determinar sua localização com segurança. Aguarde um pouco ou procure um local com melhor sinal e tente novamente.”

Se falhar por outro motivo:
> “Não foi possível atualizar sua rota neste momento. Sua rota atual foi mantida. Podemos tentar novamente daqui a pouco.”

Não substituir silenciosamente a posição GPS atual pela referência inicial quando a atualização manual exigir GPS confiável.

### 3.2. “Próxima”
Sempre fornecer a informação completa:
> “A próxima parada é [endereço completo]. Fica a [distância]. Há [quantidade] objetos nesse endereço.”

### 3.3. “Qual o próximo endereço?”
Resposta direta, sem distância ou quantidade:
> “A próxima parada é [endereço completo].”

### 3.4. “Repetir”
Repetir a informação completa da próxima parada: endereço, distância e quantidade de objetos. Usar o mesmo formato do comando “Próxima”.

### 3.5. “Navegar para 1, 2, 3, 4 ou 5”
Identificar a posição correspondente na lista principal, iniciar a navegação e dizer:
> “Vamos lá! Navegando para a parada [posição]: [endereço completo].”

A posição é relativa à lista principal atual, não a uma lista antiga ou à ordem anterior ao último recálculo.

### 3.6. “Navegar para [endereço e número]”
Pesquisar em toda a lista de paradas pendentes, não apenas nas cinco primeiras.
- Resultado único:
  > “Encontrei! Navegando para [endereço completo].”
- Mais de um resultado:
  > “Encontrei mais de uma parada com esse endereço. Qual delas você deseja?”
  Aguardar desambiguação antes de iniciar a navegação.
- Nenhum resultado:
  > “Não encontrei esse endereço entre as paradas pendentes. Confira o endereço e tente novamente.”

### 3.7. “Chegamos”
Confirmar **exatamente a parada para a qual a navegação foi iniciada**, mesmo que ela não seja a próxima na ordem da lista. Usar a mesma ação de confirmação da interface, incluindo atualização da lista e aprendizado de localização GPS, quando aplicável.
- Se houver destino ativo identificável, executar a confirmação e, somente após sucesso, dizer:
  > “Entrega confirmada! Podemos seguir para a próxima.”
- Se não houver destino de navegação identificável, não confirmar nenhuma parada e pedir esclarecimento.
- Nunca inferir chegada apenas por proximidade geográfica.

### 3.8. “Confirmar 1, 2, 3, 4 ou 5”
Antes da baixa, dizer:
> “Você deseja confirmar a parada [posição], [endereço completo]?”

Aguardar confirmação verbal explícita. Somente então executar a mesma ação de confirmação da interface. Após sucesso:
> “Parada confirmada com sucesso!”

Se a resposta for negativa, ambígua ou não reconhecida, não efetuar a baixa.

### 3.9. “Pular essa”
Mover a parada atual para o final da sequência, sem marcá-la como concluída. Responder:
> “Tudo bem! Vou deixar essa entrega para depois e seguir para a próxima.”

Atualizar a lista principal após a alteração.

### 3.10. “Voltar uma”
Informar a parada anterior, sem alterar a ordem e sem iniciar navegação automaticamente:
> “Você está voltando para a parada anterior: [endereço completo].”

### 3.11. “Cancelar navegação”
Encerrar somente a navegação ativa. Não confirmar, excluir nem pular a parada. Responder:
> “Navegação cancelada. A entrega continua pendente na sua rota.”

### 3.12. “Quanto falta?”
Informar separadamente o total de objetos e o total de paradas pendentes:
> “Você ainda tem [quantidade] objetos para entregar, distribuídos em [quantidade] paradas.”

Quando não houver pendências:
> “Parabéns! Todas as entregas da rota foram concluídas.”

### 3.13. “Resumo da rota”
Com pendências:
> “Você tem [quantidade] paradas e [quantidade] objetos restantes. A próxima parada é [endereço completo].”

Rota concluída:
> “Sua rota foi concluída! Não há mais paradas pendentes.”

### 3.14. “Tem algo perto?”
Considerar somente paradas pendentes. Quando houver paradas próximas, citar **até as três mais próximas**, em ordem crescente de distância, informando endereço completo e distância de cada uma. Se houver apenas uma ou duas, citar somente as disponíveis.

Se não houver nenhuma parada dentro do critério de proximidade:
> “Não encontrei outras paradas próximas. A próxima da sua lista fica na [endereço completo], a [distância].”

As distâncias e a ordenação devem ser calculadas com dados reais e confiáveis; nunca inventar distâncias. O uso de distância viária em vez de linha reta para este comando deve ser mantido consistente com a disponibilidade do roteamento e sinalizado quando não puder ser calculado.

### 3.15. “Onde estamos?”
Informar a rua ou referência mais próxima e o bairro, quando disponíveis. Também pode informar paradas próximas, desde que haja localização confiável. Exemplo:
> “Estamos próximos à [rua ou referência], no bairro [bairro].”

Se o GPS estiver indisponível ou impreciso, avisar por voz e não inventar localização.

## 4. Alertas automáticos

### 4.1. Aproximação viária — regra aprovada
- O limite é **300 metros ou menos pelo percurso viário**, e não em raio ou distância em linha reta.
- Monitorar as paradas pendentes e calcular a aproximação pela malha viária realmente acessível ao veículo.
- Respeitar mão única, sentido de circulação, restrições e acessos disponíveis.
- Não anunciar antecipadamente uma parada em rua paralela, do outro lado de barreira ou sem acesso viário adequado, mesmo que esteja perto em linha reta.
- Organizar os avisos conforme a ordem de aproximação no percurso viário real.
- Cada parada deve gerar seu próprio aviso quando entrar no limite viário de 300 metros. Não ignorar paradas intermediárias próximas.
- Evitar repetir o aviso da mesma parada durante o mesmo ciclo de aproximação. Reiniciar o ciclo somente quando houver uma nova aproximação legítima, como após afastamento e retorno ou novo planejamento.
- Exemplo de aviso:
  > “Atenção! Próxima parada a aproximadamente [distância] metros, na [endereço completo].”
- A distância anunciada deve refletir o percurso viário calculado, não uma estimativa em linha reta.

### 4.2. Vários objetos na mesma parada
Quando a parada tiver mais de um objeto, integrar a informação ao aviso de aproximação:
> “Estamos chegando à [endereço]. Lembrete: você tem [quantidade] objetos para entregar nesta parada.”

Evitar duas falas seguidas para a mesma parada.

### 4.3. Outras paradas no mesmo percurso
Quando houver outras paradas pendentes acessíveis no mesmo trecho/percurso viário, avisar:
> “Você também tem mais [quantidade] paradas próximas neste percurso.”

Considerar acessibilidade e sentido de circulação. Não tratar proximidade em linha reta como prova de acesso.

### 4.4. Falha e recuperação do GPS
- Ao perder GPS confiável, avisar uma vez:
  > “Estou sem sinal de GPS confiável. Vou manter sua rota, mas não consigo informar distâncias ou aproximações neste momento.”
- Suspender anúncios baseados em posição, distância ou aproximação enquanto o GPS não for confiável.
- Preservar a sequência e os dados da rota.
- Ao recuperar sinal confiável, dizer:
  > “GPS recuperado! Sua localização foi atualizada. Podemos continuar.”
- Recuperar o GPS não deve recalcular automaticamente a sequência. A atualização manual continua necessária para recalcular a rota.
- Evitar repetir alertas de perda/recuperação sem uma nova mudança real de estado.

## 5. Prioridade e comportamento da fala durante a condução

Prioridade das mensagens:
1. Alertas importantes de segurança e instruções de navegação.
2. Alertas de aproximação da próxima parada.
3. Informações sobre múltiplos objetos e outras paradas no percurso.
4. Informações secundárias e consultas gerais.

A Rute não deve interromper uma instrução importante de navegação para falar de um aviso secundário. Agrupar informações relacionadas quando possível, evitar mensagens consecutivas desnecessárias e descartar avisos que tenham ficado obsoletos antes de serem falados.

## 6. Segurança e consistência

- “Chegamos” só pode confirmar o destino cuja navegação foi realmente iniciada e registrado como destino ativo.
- A confirmação por voz deve reutilizar a mesma lógica da interface, sem criar um caminho paralelo de baixa.
- Ações de confirmação por posição exigem confirmação verbal explícita.
- Não inventar endereço, coordenada, distância, tempo, localização ou quantidade.
- Distinguir sempre objetos de paradas.
- Reconhecer números alfanuméricos de endereço, como 125A.
- Atualizar a lista principal após confirmações, pulos e recálculos.
- Um aviso de aproximação nunca deve marcar uma parada como concluída.
- Se dados de GPS ou roteamento estiverem ausentes ou desatualizados, declarar a limitação e não fabricar um resultado.

## 7. Auditoria da implementação atual

Auditoria do código consultado na branch `fix/rotafacil-osrm-oneway-routing`:
- **Implementado no protótipo atual:** serviço Android em primeiro plano, palavra de ativação “Ei, Rute”, reconhecimento pt-BR com preferência por offline, TTS em pt-BR com taxa/tom 1.0, resposta de ativação aprovada, persistência da rota vinculada aos serviços para recuperação após reinício e receptores da Activity mantidos enquanto ela existir, inclusive após `onStop`.
- **Comandos implementados:** próxima/repetir, busca de endereço com desambiguação verbal, navegação por posição ou endereço, confirmação do destino ativo, confirmação verbal de 1–5, pular, voltar uma (somente informa a parada anterior), cancelar navegação, quanto falta, resumo, tem algo perto e onde estamos. Os pontos diários também entram na lista de voz, navegação, confirmação, reordenação e contagens.
- **Atualização por voz:** “Atualizar” verifica GPS recente e preciso, inicia o recálculo e informa o resultado após o cálculo terminar; em falha, informa que a sequência atual foi mantida.
- **Alertas automáticos:** a Rute consulta distâncias pela malha viária OSRM e anuncia paradas a até 300 m; considera entregas e pontos diários, conta os objetos na parada e evita repetição contínua. O serviço GPS atualiza a posição com frequência maior durante a rota ativa.
- **GPS:** o serviço monitora observações recentes, anuncia perda de sinal confiável uma vez e anuncia recuperação quando volta a receber posição recente e precisa. A recuperação não reinicia a sequência da rota.
- **Fala:** fila com prioridade (segurança/GPS, navegação e consultas gerais), sem interromper a frase que já está sendo reproduzida; avisos pendentes expiram para não anunciar aproximações antigas.
- **Menus e cargas:** fluxos independentes de Carregar PDF, Colar lista, + Carga e Finalizar rota; + Carga preserva o ciclo diário existente e Carregar PDF inicia um novo ciclo.
- **Limitações ainda abertas:** o encaminhamento de comandos e o cálculo de aproximações dependem de a Activity permanecer viva; a detecção de GPS depende do serviço de aprendizado estar ativo; ainda faltam testes reais com tela apagada, permissões, rede, GPS fraco, mão única, desvios, várias paradas próximas e confirmação do destino externo no Google Maps.
- As aproximações só são anunciadas quando há posição recente/precisa e distâncias OSRM válidas. Se o GPS ou o serviço de roteamento não fornecer dados confiáveis, a Rute não inventa distâncias.
- Portanto, **a Rute está funcionalmente integrada no protótipo, mas ainda não pode ser declarada pronta para uso operacional sem os testes de campo e as limitações acima resolvidas**.
## 8. Plano de implementação e testes

1. Conectar o serviço de voz ao mesmo repositório/estado de rota usado pela interface; eliminar estruturas JSON paralelas ou não verificadas.
2. Criar uma camada única de ações da rota, reutilizada pela interface e pela Rute: navegar, confirmar, pular, cancelar e atualizar.
3. Registrar o destino de navegação ativo de forma persistente e confirmar exatamente esse destino com “Chegamos”.
4. Implementar reconhecimento dos comandos e diálogos de desambiguação/confirmação, com respostas aprovadas neste documento.
5. Integrar localização GPS e roteamento viário real para calcular distâncias, ordem de aproximação e alertas de 300 m, respeitando sentidos e restrições.
6. Implementar fila de fala com prioridades, deduplicação e descarte de avisos obsoletos.
7. Tratar perda/recuperação de GPS sem perder a rota nem recalcular automaticamente.
8. Validar permissões, serviço em primeiro plano, tela apagada, consumo, rede e compatibilidade com diferentes mecanismos TTS/SpeechRecognizer.
9. Executar testes de campo com várias paradas próximas, ruas paralelas, mão única, desvios, múltiplos objetos, GPS fraco e destino de navegação diferente da próxima parada da lista.
10. Só declarar a Rute pronta após todos os comandos e alertas acima estarem implementados e testados em APK instalável.

---
Documento de referência funcional. Alterações futuras devem preservar as decisões aprovadas e registrar explicitamente qualquer mudança.
