import 'ai_context.dart';

const aiDefaultBaseUrl = 'https://api.openai.com/v1';

class AiModelSettings {
  const AiModelSettings({
    this.baseUrl = aiDefaultBaseUrl,
    this.model = 'gpt-4.1-mini',
    this.temperature = 0.7,
    this.maxTokens = 1024,
    this.timeoutSeconds = 60,
  });

  final String baseUrl;
  final String model;
  final double temperature;
  final int maxTokens;

  /// Inactivity timeout while streaming, and each connection/response stage.
  final int timeoutSeconds;

  String? validate({bool allowLoopbackHttpForTests = false}) {
    final url = Uri.tryParse(baseUrl.trim());
    if (url == null ||
        !url.hasAuthority ||
        url.host.isEmpty ||
        url.userInfo.isNotEmpty ||
        url.hasQuery ||
        url.hasFragment ||
        (url.scheme != 'https' &&
            !(allowLoopbackHttpForTests &&
                url.scheme == 'http' &&
                (url.host == 'localhost' ||
                    url.host == '127.0.0.1' ||
                    url.host == '::1')))) {
      return 'API 地址必须是无账号、无查询参数的 HTTPS URL';
    }
    if (baseUrl.length > 2048 ||
        model.trim().isEmpty ||
        model.trim().length > 128 ||
        model.contains(RegExp(r'[\r\n]'))) {
      return '模型名称或 API 地址无效';
    }
    if (!temperature.isFinite ||
        temperature < 0 ||
        temperature > 2 ||
        maxTokens < 1 ||
        maxTokens > 32768 ||
        timeoutSeconds < 5 ||
        timeoutSeconds > 300) {
      return '采样参数、输出长度或超时时间超出允许范围';
    }
    return null;
  }

  Uri endpoint({bool allowLoopbackHttpForTests = false}) {
    final error = validate(
      allowLoopbackHttpForTests: allowLoopbackHttpForTests,
    );
    if (error != null) throw FormatException(error);
    final url = Uri.parse(baseUrl.trim());
    var path = url.path.replaceFirst(RegExp(r'/+$'), '');
    if (!path.endsWith('/chat/completions')) {
      if (path.isEmpty) path = '/v1';
      path += '/chat/completions';
    }
    return url.replace(path: path, query: null, fragment: null);
  }

  AiModelSettings copyWith({
    String? baseUrl,
    String? model,
    double? temperature,
    int? maxTokens,
    int? timeoutSeconds,
  }) => AiModelSettings(
    baseUrl: baseUrl ?? this.baseUrl,
    model: model ?? this.model,
    temperature: temperature ?? this.temperature,
    maxTokens: maxTokens ?? this.maxTokens,
    timeoutSeconds: timeoutSeconds ?? this.timeoutSeconds,
  );

  Map<String, Object?> toJson() => {
    'baseUrl': baseUrl,
    'model': model,
    'temperature': temperature,
    'maxTokens': maxTokens,
    'timeoutSeconds': timeoutSeconds,
  };

  factory AiModelSettings.fromJson(Object? json) {
    if (json is! Map) throw const FormatException('Invalid AI settings');
    final baseUrl = json['baseUrl'];
    final model = json['model'];
    final temp = json['temperature'];
    final tokens = json['maxTokens'];
    final timeout = json['timeoutSeconds'];
    if (baseUrl is! String ||
        model is! String ||
        temp is! num ||
        tokens is! int ||
        timeout is! int) {
      throw const FormatException('Invalid AI settings fields');
    }
    final parsed = AiModelSettings(
      baseUrl: baseUrl,
      model: model,
      temperature: temp.toDouble(),
      maxTokens: tokens,
      timeoutSeconds: timeout,
    );
    if (parsed.validate() != null) {
      throw const FormatException('Invalid persisted AI settings');
    }
    return parsed;
  }
}

enum AiRole { user, assistant }

enum AiMessageState { complete, streaming, interrupted, failed }

/// Local evidence only. A failed/cancelled completion may still have reached
/// the provider; none of these states authorizes an automatic retry.
enum AiSendState { saved, deliveryUnknown, complete, failed, cancelled }

class AiSendAttempt {
  const AiSendAttempt({
    required this.id,
    required this.responseMessageId,
    required this.createdAt,
    required this.state,
  });

  final String id;
  final String responseMessageId;
  final DateTime createdAt;
  final AiSendState state;

  AiSendAttempt copyWith({required AiSendState state}) => AiSendAttempt(
    id: id,
    responseMessageId: responseMessageId,
    createdAt: createdAt,
    state: state,
  );

  Map<String, Object?> toJson() => {
    'id': id,
    'responseMessageId': responseMessageId,
    'createdAt': createdAt.toIso8601String(),
    'state': state.name,
  };

  factory AiSendAttempt.fromJson(Object? json) {
    if (json is! Map ||
        !_aiId(json['id']) ||
        !_aiId(json['responseMessageId']) ||
        json['createdAt'] is! String) {
      throw const FormatException('Invalid AI send attempt');
    }
    final time = DateTime.tryParse(json['createdAt'] as String);
    final state = AiSendState.values
        .where((s) => s.name == json['state'])
        .firstOrNull;
    if (time == null || state == null || state == AiSendState.saved) {
      throw const FormatException('Invalid AI send attempt state');
    }
    return AiSendAttempt(
      id: json['id'] as String,
      responseMessageId: json['responseMessageId'] as String,
      createdAt: time,
      state: state,
    );
  }
}

bool _aiId(Object? value, [int max = 100]) =>
    value is String &&
    value.isNotEmpty &&
    value.length <= max &&
    RegExp(r'^[A-Za-z0-9._:-]+$').hasMatch(value);

/// Returned only from persisted history, never from a navigation/HTTP ACK.
class AiMessageReceipt {
  const AiMessageReceipt({
    required this.requestId,
    required this.conversationId,
    required this.userMessageId,
    required this.attempts,
  });

  final String requestId;
  final String conversationId;
  final String userMessageId;
  final List<AiSendAttempt> attempts;
  AiSendState get state => attempts.lastOrNull?.state ?? AiSendState.saved;
  String? get attemptId => attempts.lastOrNull?.id;
  String? get responseMessageId => attempts.lastOrNull?.responseMessageId;
}

class AiChatMessage {
  const AiChatMessage({
    required this.id,
    required this.role,
    required this.content,
    this.state = AiMessageState.complete,
    this.contexts = const [],
    this.requestId,
    this.attempts = const [],
  });

  final String id;
  final AiRole role;
  final String content;
  final AiMessageState state;
  final List<AiChatContext> contexts;

  /// Stable identity of one user message. Explicit retry adds an attempt,
  /// rather than adding the same user message again.
  final String? requestId;
  final List<AiSendAttempt> attempts;

  AiChatMessage copyWith({
    String? content,
    AiMessageState? state,
    String? requestId,
    List<AiSendAttempt>? attempts,
  }) => AiChatMessage(
    id: id,
    role: role,
    content: content ?? this.content,
    state: state ?? this.state,
    contexts: contexts,
    requestId: requestId ?? this.requestId,
    attempts: attempts ?? this.attempts,
  );

  Map<String, Object?> toJson() => {
    'id': id,
    'role': role.name,
    'content': content,
    'state': state.name,
    'contexts': contexts.map((c) => c.toJson()).toList(),
    if (requestId != null) 'requestId': requestId,
    if (attempts.isNotEmpty)
      'attempts': attempts.map((a) => a.toJson()).toList(),
  };

  factory AiChatMessage.fromJson(Object? json) {
    if (json is! Map) throw const FormatException('Invalid AI message');
    final id = json['id'], role = json['role'], content = json['content'];
    final state = json['state'];
    final contexts = json['contexts'];
    if (id is! String ||
        id.isEmpty ||
        id.length > 100 ||
        content is! String ||
        content.length > 120000 ||
        contexts is! List ||
        contexts.length > 8) {
      throw const FormatException('Invalid AI message fields');
    }
    final parsedRole = AiRole.values.where((v) => v.name == role).firstOrNull;
    final parsedState = AiMessageState.values
        .where((v) => v.name == state)
        .firstOrNull;
    if (parsedRole == null || parsedState == null) {
      throw const FormatException('Invalid AI message role/state');
    }
    final requestId = json['requestId'];
    final rawAttempts = json['attempts'] ?? const [];
    if ((requestId != null && !_aiId(requestId, 128)) ||
        rawAttempts is! List ||
        rawAttempts.length > 128 ||
        (parsedRole != AiRole.user &&
            (requestId != null || rawAttempts.isNotEmpty)) ||
        (rawAttempts.isNotEmpty && requestId == null)) {
      throw const FormatException('Invalid AI message identity');
    }
    final attempts = rawAttempts
        .map(AiSendAttempt.fromJson)
        .toList(growable: false);
    if (attempts.map((a) => a.id).toSet().length != attempts.length ||
        attempts.map((a) => a.responseMessageId).toSet().length !=
            attempts.length) {
      throw const FormatException('Duplicate AI send attempts');
    }
    return AiChatMessage(
      id: id,
      role: parsedRole,
      content: content,
      // A killed process cannot resume an old HTTP stream.
      state: parsedState == AiMessageState.streaming
          ? AiMessageState.interrupted
          : parsedState,
      contexts: contexts.map(AiChatContext.fromJson).toList(growable: false),
      requestId: requestId as String?,
      attempts: attempts,
    );
  }

  String get wireContent {
    if (contexts.isEmpty) return content;
    return contexts.map((item) => item.asPromptFragment()).join('\n\n') +
        '\n\n[用户问题]\n' +
        content;
  }
}

class AiConversation {
  const AiConversation({
    required this.id,
    required this.title,
    required this.updatedAt,
    required this.messages,
  });

  final String id;
  final String title;
  final DateTime updatedAt;
  final List<AiChatMessage> messages;

  AiConversation copyWith({
    String? title,
    DateTime? updatedAt,
    List<AiChatMessage>? messages,
  }) => AiConversation(
    id: id,
    title: title ?? this.title,
    updatedAt: updatedAt ?? this.updatedAt,
    messages: messages ?? this.messages,
  );

  Map<String, Object?> toJson() => {
    'id': id,
    'title': title,
    'updatedAt': updatedAt.toIso8601String(),
    'messages': messages.map((m) => m.toJson()).toList(),
  };

  factory AiConversation.fromJson(Object? json) {
    if (json is! Map) throw const FormatException('Invalid AI conversation');
    final id = json['id'], title = json['title'];
    final time = json['updatedAt'], messages = json['messages'];
    if (id is! String ||
        id.isEmpty ||
        id.length > 100 ||
        title is! String ||
        title.length > 120 ||
        time is! String ||
        messages is! List ||
        messages.length > 600) {
      throw const FormatException('Invalid AI conversation fields');
    }
    final updatedAt = DateTime.tryParse(time);
    if (updatedAt == null) throw const FormatException('Invalid AI timestamp');
    return AiConversation(
      id: id,
      title: title,
      updatedAt: updatedAt,
      messages: messages.map(AiChatMessage.fromJson).toList(growable: false),
    );
  }
}

class AiChatData {
  const AiChatData({
    this.settings = const AiModelSettings(),
    this.activeConversationId,
    this.conversations = const [],
    this.retiredRequestIds = const [],
    this.requestLedgerSealed = false,
  });

  /// Opaque IDs only, never deleted message text. No eviction: once this fills,
  /// further deletions seal admission of unknown requests instead of making an
  /// old request eligible to send again. Deletion itself remains available.
  static const retiredRequestCapacity = 65536;

  final AiModelSettings settings;
  final String? activeConversationId;
  final List<AiConversation> conversations;
  final List<String> retiredRequestIds;
  final bool requestLedgerSealed;

  AiChatData copyWith({
    AiModelSettings? settings,
    String? activeConversationId,
    bool clearActive = false,
    List<AiConversation>? conversations,
    List<String>? retiredRequestIds,
    bool? requestLedgerSealed,
  }) => AiChatData(
    settings: settings ?? this.settings,
    activeConversationId: clearActive
        ? null
        : (activeConversationId ?? this.activeConversationId),
    conversations: conversations ?? this.conversations,
    retiredRequestIds: retiredRequestIds ?? this.retiredRequestIds,
    requestLedgerSealed: requestLedgerSealed ?? this.requestLedgerSealed,
  );

  bool isRetiredRequest(String requestId) =>
      retiredRequestIds.contains(requestId);

  bool canAdmitRequest(String requestId) =>
      !isRetiredRequest(requestId) &&
      (!requestLedgerSealed || receiptForRequest(requestId) != null);

  /// Preserve retirement evidence across stale snapshots, privacy pruning and
  /// all writers using the existing history authority. A sealed ledger also
  /// rejects IDs absent from the previous active history, including overflow
  /// IDs which could not fit in the explicit retirement list.
  AiChatData protectRequestsFrom(AiChatData previous) {
    final retired = <String>{
      ...previous.retiredRequestIds,
      ...retiredRequestIds,
    };
    final priorActive = <String>{
      for (final c in previous.conversations)
        for (final m in c.messages)
          if (m.requestId != null) m.requestId!,
    };
    final proposedActive = <String>{
      for (final c in conversations)
        for (final m in c.messages)
          if (m.requestId != null) m.requestId!,
    };
    retired.addAll(priorActive.difference(proposedActive));
    var sealed =
        previous.requestLedgerSealed ||
        requestLedgerSealed ||
        retired.length > retiredRequestCapacity;
    final kept = conversations
        .where(
          (c) => !c.messages.any(
            (m) =>
                m.requestId != null &&
                (retired.contains(m.requestId) ||
                    (sealed && !priorActive.contains(m.requestId))),
          ),
        )
        .toList();
    final keptActive = <String>{
      for (final c in kept)
        for (final m in c.messages)
          if (m.requestId != null) m.requestId!,
    };
    retired.addAll(priorActive.difference(keptActive));
    sealed = sealed || retired.length > retiredRequestCapacity;
    final active = kept.any((c) => c.id == activeConversationId)
        ? activeConversationId
        : null;
    return copyWith(
      conversations: kept,
      activeConversationId: active,
      clearActive: active == null,
      retiredRequestIds: List.unmodifiable(
        retired.take(retiredRequestCapacity),
      ),
      requestLedgerSealed: sealed,
    );
  }

  Map<String, Object?> toJson() => {
    'schemaVersion': 3,
    'settings': settings.toJson(),
    'activeConversationId': activeConversationId,
    'conversations': conversations.map((c) => c.toJson()).toList(),
    'retiredRequestIds': retiredRequestIds,
    'requestLedgerSealed': requestLedgerSealed,
  };

  factory AiChatData.fromJson(Object? json) {
    if (json is! Map ||
        !const [1, 2, 3].contains(json['schemaVersion']) ||
        json['conversations'] is! List) {
      throw const FormatException('Unsupported AI history schema');
    }
    final entries = json['conversations'] as List;
    if (entries.length > 80) {
      throw const FormatException('AI history exceeds limit');
    }
    final conversations = entries.map(AiConversation.fromJson).toList();
    final ids = conversations.map((c) => c.id).toSet();
    if (ids.length != conversations.length) {
      throw const FormatException('Duplicate AI conversation IDs');
    }
    final requestIds = <String>{};
    final attemptIds = <String>{};
    for (final conversation in conversations) {
      if (conversation.messages.map((m) => m.id).toSet().length !=
          conversation.messages.length) {
        throw const FormatException('Duplicate AI message IDs');
      }
      for (final message in conversation.messages) {
        if (message.requestId != null && !requestIds.add(message.requestId!)) {
          throw const FormatException('Duplicate AI request IDs');
        }
        for (final attempt in message.attempts) {
          if (!attemptIds.add(attempt.id)) {
            throw const FormatException('Duplicate AI attempt IDs');
          }
        }
      }
    }
    final retired = json['retiredRequestIds'] ?? const [];
    final sealed = json['requestLedgerSealed'] ?? false;
    if (retired is! List ||
        retired.length > retiredRequestCapacity ||
        retired.any((id) => !_aiId(id, 128)) ||
        retired.toSet().length != retired.length ||
        sealed is! bool ||
        (json['schemaVersion'] == 3 &&
            (!json.containsKey('retiredRequestIds') ||
                !json.containsKey('requestLedgerSealed'))) ||
        retired.any(requestIds.contains)) {
      throw const FormatException('Invalid AI request retirement ledger');
    }
    final active = json['activeConversationId'];
    if (active != null && active is! String) {
      throw const FormatException('Invalid active conversation ID');
    }
    return AiChatData(
      settings: AiModelSettings.fromJson(json['settings']),
      activeConversationId: active is String && ids.contains(active)
          ? active
          : null,
      conversations: conversations,
      retiredRequestIds: List.unmodifiable(retired.cast<String>()),
      requestLedgerSealed: sealed,
    );
  }

  AiMessageReceipt? receiptForRequest(String requestId) {
    for (final conversation in conversations) {
      for (final message in conversation.messages) {
        if (message.requestId == requestId) {
          return AiMessageReceipt(
            requestId: requestId,
            conversationId: conversation.id,
            userMessageId: message.id,
            attempts: List.unmodifiable(message.attempts),
          );
        }
      }
    }
    return null;
  }
}
